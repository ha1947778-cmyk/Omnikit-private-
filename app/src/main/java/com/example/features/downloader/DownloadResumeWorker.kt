package com.example.features.downloader

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.OmnikitApplication
import com.example.core.database.QueueStatus
import com.example.core.network.NetworkClients
import com.example.features.downloader.providers.MediaPlatform
import java.io.File

class DownloadResumeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? OmnikitApplication ?: return Result.failure()
        val queueRepo = app.container.downloadQueueRepository
        val activeTasks = queueRepo.getActiveTasks()
        if (activeTasks.isEmpty()) return Result.success()

        // Prefer promoting into the dedicated foreground service when allowed
        for (task in activeTasks) {
            if (isStopped) break
            val workDir = queueRepo.taskWorkDir(task.taskId)
            val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
                ?: MediaPlatform.DIRECT
            val fileStem = MediaDownloaderEngine.buildSanitizedBaseName(platform, null, task.title)

            val outcome = if (task.isDirectFile) {
                val ext = task.outputContainer.ifBlank { "mp4" }
                val partFile = File(workDir, "$fileStem.$ext.part")
                DirectResumeDownloader.downloadWithResume(
                    client = NetworkClients.okHttpClient,
                    url = task.url,
                    targetPartFile = partFile,
                    expectedETag = task.eTag,
                    onMetaDiscovered = { _, _ -> },
                    onProgress = { }
                ).mapCatching { dl ->
                    val mime = dl.mimeType.takeIf { it != "application/octet-stream" }
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: "video/mp4"
                    val finalExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: ext
                    val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                        context = applicationContext,
                        sourceFile = dl.file,
                        desiredFileName = "$fileStem.$finalExt",
                        mimeType = mime
                    )
                    workDir.deleteRecursively()
                    saved
                }
            } else {
                val request = YtDlpEngine.buildDownloadRequest(
                    url = task.url,
                    outputDir = workDir,
                    fileStem = fileStem,
                    formatSelector = task.formatSelector,
                    outputContainer = task.outputContainer,
                    isAudioOnly = task.isAudioOnly,
                    audioBitrateKbps = task.audioBitrateKbps
                )
                queueRepo.updateProgress(task.taskId, QueueStatus.DOWNLOADING, -1, 0L, task.totalBytes, "", "")
                val res = YtDlpEngine.executeDownload(
                    context = applicationContext,
                    processId = task.taskId,
                    request = request,
                    onProgress = { }
                )
                if (res.isFailure) {
                    kotlin.Result.failure(res.exceptionOrNull() ?: IllegalStateException("Download failed."))
                } else {
                    val produced = workDir.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".aria2") && !it.name.endsWith(".ytdl") }
                        ?.maxByOrNull { it.length() }
                    if (produced == null) {
                        kotlin.Result.failure(IllegalStateException("Output file missing."))
                    } else {
                        val ext = produced.extension.lowercase().ifBlank { task.outputContainer.ifBlank { "mp4" } }
                        val mime = when (ext) {
                            "mp3" -> "audio/mpeg"
                            "m4a" -> "audio/mp4"
                            "opus" -> "audio/ogg"
                            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
                        }
                        runCatching {
                            val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                                context = applicationContext,
                                sourceFile = produced,
                                desiredFileName = "$fileStem.$ext",
                                mimeType = mime
                            )
                            workDir.deleteRecursively()
                            saved
                        }
                    }
                }
            }

            outcome.onSuccess { saved ->
                queueRepo.markCompleted(task, saved)
                DownloadNotificationHelper.showDownloadCompleteNotification(
                    context = applicationContext,
                    fileName = saved.fileName,
                    playablePathOrUri = saved.playablePathOrUri,
                    mimeType = saved.mimeType,
                    taskId = task.taskId
                )
            }.onFailure { err ->
                queueRepo.markFailed(task.taskId, err.message ?: "Download failed.")
            }
        }
        return Result.success()
    }
}
