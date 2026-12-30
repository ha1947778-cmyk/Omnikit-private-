package com.example.features.downloader

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.OmnikitApplication
import com.example.core.network.NetworkClients
import com.example.features.downloader.providers.MediaPlatform
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File

class DownloadResumeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? OmnikitApplication ?: return Result.failure()
        val queueRepo = app.container.downloadQueueRepository
        val extractorClient = app.container.remoteExtractorClient
        val updateManager = app.container.apkUpdateManager

        val activeTasks = queueRepo.getActiveTasks()
        if (activeTasks.isEmpty()) return Result.success()

        for (rawTask in activeTasks) {
            if (isStopped) break
            var task = rawTask
            if (!task.isAppUpdate && task.needsRefetchOnResume) {
                val freshMeta = extractorClient.fetchMediaInfo(task.url).getOrNull()
                val matched = freshMeta?.options?.firstOrNull { it.id == task.formatId }
                    ?: freshMeta?.options?.firstOrNull()
                if (matched?.directUrl != null) {
                    queueRepo.updateRefreshedUrls(
                        taskId = task.taskId,
                        resolvedUrl = matched.directUrl,
                        audioUrl = matched.audioUrl.orEmpty(),
                        acceptRanges = matched.acceptRanges
                    )
                    task = task.copy(
                        resolvedUrl = matched.directUrl,
                        audioUrl = matched.audioUrl.orEmpty(),
                        acceptRanges = matched.acceptRanges,
                        needsRefetchOnResume = false
                    )
                }
            }

            val outcome = if (task.isAppUpdate) {
                runAppUpdate(queueRepo, updateManager, task)
            } else if (!task.isAudioOnly && task.audioUrl.isNotBlank()) {
                runAdaptiveMuxed(queueRepo, task)
            } else {
                runSingleStream(queueRepo, task)
            }

            outcome.onSuccess { saved ->
                queueRepo.markCompleted(task, saved)
                if (task.isAppUpdate) {
                    DownloadNotificationHelper.showUpdateReadyNotification(
                        context = applicationContext,
                        versionName = task.targetVersionName.ifBlank { task.title },
                        taskId = task.taskId
                    )
                } else {
                    DownloadNotificationHelper.showDownloadCompleteNotification(
                        context = applicationContext,
                        fileName = saved.fileName,
                        playablePathOrUri = saved.playablePathOrUri,
                        mimeType = saved.mimeType,
                        taskId = task.taskId
                    )
                }
            }.onFailure { err ->
                queueRepo.flushByteOffsetsToDb(task)
                queueRepo.markFailed(task.taskId, err.message ?: "Download failed.")
            }
        }
        return Result.success()
    }

    private suspend fun runAppUpdate(
        queueRepo: DownloadQueueRepository,
        updateManager: com.example.updater.ApkUpdateManager,
        task: com.example.core.database.DownloadQueueEntity
    ): kotlin.Result<DownloadSavedResult> {
        val updatesDir = File(applicationContext.filesDir, "updates").apply { mkdirs() }
        val versionName = task.targetVersionName.ifBlank { "latest" }
        val partFile = File(updatesDir, "Omnikit-v$versionName.apk.part")
        val targetApk = File(updatesDir, "Omnikit-v$versionName.apk")
        queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, task.eTag, task.totalBytes)

        return DirectResumeDownloader.downloadWithResume(
            client = NetworkClients.downloadClient,
            url = task.resolvedUrl.ifBlank { task.url },
            targetPartFile = partFile,
            expectedETag = task.eTag,
            allowMultiRange = true,
            onMetaDiscovered = { _, _ -> },
            onProgress = { }
        ).mapCatching { dl ->
            if (targetApk.exists()) targetApk.delete()
            if (!dl.file.renameTo(targetApk)) {
                dl.file.copyTo(targetApk, overwrite = true)
                dl.file.delete()
            }
            val verified = updateManager.verifyReadyApkFile(
                apkFile = targetApk,
                expectedSha256 = task.expectedSha256,
                expectedSizeBytes = if (task.totalBytes > 0L) task.totalBytes else -1L,
                expectedMinVersionCode = task.targetVersionCode
            ).getOrThrow()
            DownloadSavedResult(
                fileName = verified.name,
                playablePathOrUri = verified.absolutePath,
                mimeType = "application/vnd.android.package-archive",
                sizeBytes = verified.length(),
                displayLocation = verified.absolutePath
            )
        }
    }

    private suspend fun runSingleStream(
        queueRepo: DownloadQueueRepository,
        task: com.example.core.database.DownloadQueueEntity
    ): kotlin.Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
            ?: MediaPlatform.DIRECT
        val fileStem = MediaDownloaderEngine.buildSanitizedBaseName(platform, null, task.title)
        val ext = task.outputContainer.ifBlank { if (task.isAudioOnly) "mp3" else "mp4" }
        val partFile = File(workDir, "$fileStem.$ext.part")

        return DirectResumeDownloader.downloadWithResume(
            client = NetworkClients.downloadClient,
            url = task.resolvedUrl.ifBlank { task.url },
            targetPartFile = partFile,
            expectedETag = task.eTag,
            allowMultiRange = task.acceptRanges || task.isDirectFile,
            onMetaDiscovered = { _, _ -> },
            onProgress = { }
        ).mapCatching { dl ->
            val mime = when (ext.lowercase()) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "opus", "ogg" -> "audio/ogg"
                "mp4" -> "video/mp4"
                else -> dl.mimeType.takeIf { it != "application/octet-stream" }
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: "application/octet-stream"
            }
            val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                context = applicationContext,
                sourceFile = dl.file,
                desiredFileName = "$fileStem.$ext",
                mimeType = mime
            )
            workDir.deleteRecursively()
            saved
        }
    }

    private suspend fun runAdaptiveMuxed(
        queueRepo: DownloadQueueRepository,
        task: com.example.core.database.DownloadQueueEntity
    ): kotlin.Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
            ?: MediaPlatform.DIRECT
        val fileStem = MediaDownloaderEngine.buildSanitizedBaseName(platform, null, task.title)
        val videoPart = File(workDir, "${fileStem}_video.mp4.part")
        val audioPart = File(workDir, "${fileStem}_audio.m4a.part")
        val mergedFile = File(workDir, "$fileStem.mp4")

        val pairResult = runCatching {
            coroutineScope {
                val videoJob = async {
                    DirectResumeDownloader.downloadWithResume(
                        client = NetworkClients.downloadClient,
                        url = task.resolvedUrl.ifBlank { task.url },
                        targetPartFile = videoPart,
                        expectedETag = task.eTag,
                        allowMultiRange = task.acceptRanges,
                        onMetaDiscovered = { _, _ -> },
                        onProgress = { }
                    ).getOrThrow()
                }
                val audioJob = async {
                    DirectResumeDownloader.downloadWithResume(
                        client = NetworkClients.downloadClient,
                        url = task.audioUrl,
                        targetPartFile = audioPart,
                        expectedETag = task.audioETag,
                        allowMultiRange = true,
                        onMetaDiscovered = { _, _ -> },
                        onProgress = { }
                    ).getOrThrow()
                }
                Pair(videoJob.await(), audioJob.await())
            }
        }
        val (videoDl, audioDl) = pairResult.getOrElse { return kotlin.Result.failure(it) }
        val muxRes = NativeMediaMerger.muxVideoAndAudio(videoDl.file, audioDl.file, mergedFile)
        return if (muxRes.isSuccess) {
            runCatching {
                val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                    context = applicationContext,
                    sourceFile = mergedFile,
                    desiredFileName = "$fileStem.mp4",
                    mimeType = "video/mp4"
                )
                workDir.deleteRecursively()
                saved
            }
        } else {
            val err = muxRes.exceptionOrNull()
            if (err is UnsupportedOperationException) {
                runCatching {
                    val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                        context = applicationContext,
                        sourceFile = videoDl.file,
                        desiredFileName = "$fileStem.webm",
                        mimeType = "video/webm"
                    )
                    workDir.deleteRecursively()
                    saved
                }
            } else {
                kotlin.Result.failure(err ?: IllegalStateException("Mux failed."))
            }
        }
    }
}
