package com.example.features.downloader

import android.content.Context
import android.net.Uri
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.DownloadRecordEntity
import com.example.core.database.OmnikitDao
import com.example.core.database.QueueStatus
import com.example.updater.AbiReleaseAsset
import com.example.updater.UpdateManifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class DownloadQueueRepository(
    private val context: Context,
    private val dao: OmnikitDao
) {
    fun observeQueue(): Flow<List<DownloadQueueEntity>> = dao.observeQueue()

    suspend fun getTask(taskId: String): DownloadQueueEntity? = dao.getQueueTask(taskId)

    suspend fun getActiveTasks(): List<DownloadQueueEntity> = dao.getActiveQueueTasks()

    suspend fun getPausedByUpdateTasks(): List<DownloadQueueEntity> = dao.getPausedByUpdateTasks()

    suspend fun getLatestAppUpdateTask(): DownloadQueueEntity? = dao.getLatestAppUpdateTask()

    suspend fun enqueue(
        metadata: FetchedMediaMetadata,
        option: MediaQualityOption
    ): DownloadQueueEntity = withContext(Dispatchers.IO) {
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val directTarget = option.directUrl.orEmpty().ifBlank { metadata.sourceUrl }
        val task = DownloadQueueEntity(
            taskId = taskId,
            url = metadata.sourceUrl,
            title = metadata.title,
            platform = metadata.platform.label,
            formatId = option.id,
            formatLabel = option.label,
            formatSelector = option.formatSelector,
            outputContainer = option.outputContainer,
            isAudioOnly = option.isAudioOnly,
            audioBitrateKbps = option.audioBitrateKbps,
            isDirectFile = option.isDirectFile && option.audioUrl.isNullOrBlank(),
            status = QueueStatus.QUEUED,
            progressPercent = -1,
            downloadedBytes = 0L,
            totalBytes = option.approxSizeBytes.takeIf { it > 0L } ?: -1L,
            thumbnailUrl = metadata.thumbnailUrl.orEmpty(),
            createdAt = now,
            updatedAt = now,
            resolvedUrl = directTarget,
            audioUrl = option.audioUrl.orEmpty(),
            acceptRanges = option.acceptRanges,
            isAppUpdate = false
        )
        dao.upsertQueueTask(task)
        task
    }

    suspend fun enqueueAppUpdate(
        manifest: UpdateManifest,
        asset: AbiReleaseAsset
    ): DownloadQueueEntity = withContext(Dispatchers.IO) {
        val taskId = "app_update_v${manifest.versionCode}"
        val now = System.currentTimeMillis()
        val existing = dao.getQueueTask(taskId)
        val updatesDir = File(context.filesDir, "updates").apply { mkdirs() }
        val partFile = File(updatesDir, "Omnikit-v${manifest.versionName}.apk.part")
        val finalFile = File(updatesDir, "Omnikit-v${manifest.versionName}.apk")

        // Preserve partial progress if resuming the exact same version
        val existingBytes = if (existing != null && partFile.exists()) partFile.length() else 0L
        if (existing == null && finalFile.exists()) {
            // Re-verify existing file in service
        }

        val task = DownloadQueueEntity(
            taskId = taskId,
            url = asset.apkUrl,
            title = "Omnikit Update v${manifest.versionName}",
            platform = "App Update",
            formatId = "apk_v${manifest.versionCode}",
            formatLabel = "APK v${manifest.versionName}",
            formatSelector = "apk",
            outputContainer = "apk",
            isAudioOnly = false,
            isDirectFile = true,
            status = QueueStatus.QUEUED,
            progressPercent = if (asset.sizeBytes > 0 && existingBytes > 0) {
                ((existingBytes * 100L) / asset.sizeBytes).toInt().coerceIn(0, 99)
            } else -1,
            downloadedBytes = existingBytes,
            totalBytes = asset.sizeBytes.takeIf { it > 0L } ?: -1L,
            eTag = existing?.eTag.orEmpty(),
            partialFilePath = partFile.absolutePath,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            resolvedUrl = asset.apkUrl,
            acceptRanges = true,
            isAppUpdate = true,
            expectedSha256 = asset.sha256,
            targetVersionCode = manifest.versionCode,
            targetVersionName = manifest.versionName
        )
        dao.upsertQueueTask(task)
        task
    }

    suspend fun updateProgress(
        taskId: String,
        status: String,
        progressPercent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        speedText: String,
        etaText: String
    ) {
        dao.updateQueueProgress(
            taskId = taskId,
            status = status,
            progressPercent = progressPercent.coerceIn(-1, 100),
            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
            totalBytes = if (totalBytes > 0L) totalBytes else -1L,
            speedText = speedText,
            etaText = etaText
        )
    }

    suspend fun updateResumeMeta(
        taskId: String,
        partialPath: String,
        eTag: String,
        totalBytes: Long,
        downloadedBytes: Long = -1L
    ) {
        dao.updateQueueResumeMeta(taskId, partialPath, eTag, totalBytes, downloadedBytes)
    }

    suspend fun updateAudioResumeMeta(
        taskId: String,
        audioTempPath: String,
        audioETag: String,
        audioTotalBytes: Long,
        audioDownloadedBytes: Long = -1L
    ) {
        dao.updateQueueAudioResumeMeta(taskId, audioTempPath, audioETag, audioTotalBytes, audioDownloadedBytes)
    }

    suspend fun updateRefreshedUrls(
        taskId: String,
        resolvedUrl: String,
        audioUrl: String,
        eTag: String = "",
        audioETag: String = "",
        acceptRanges: Boolean = true
    ) {
        dao.updateQueueUrlsAndETag(taskId, resolvedUrl, audioUrl, eTag, audioETag, acceptRanges)
    }

    /**
     * Flushes exact byte offsets from disk for all active media tasks and marks them PAUSED_BY_UPDATE
     * right before launching the Android package installer.
     */
    suspend fun pauseAllMediaForUpdate(excludeTaskId: String = ""): Int = withContext(Dispatchers.IO) {
        val activeMedia = dao.getActiveQueueTasks().filter { !it.isAppUpdate && it.taskId != excludeTaskId }
        for (task in activeMedia) {
            flushByteOffsetsToDb(task)
        }
        dao.pauseAllActiveMediaForUpdate(excludeTaskId = excludeTaskId)
    }

    suspend fun requeuePausedByUpdate(): Int = withContext(Dispatchers.IO) {
        dao.requeuePausedByUpdateTasks()
    }

    suspend fun flushByteOffsetsToDb(task: DownloadQueueEntity) = withContext(Dispatchers.IO) {
        val videoBytes = task.partialFilePath.takeIf { it.isNotBlank() }?.let { path ->
            File(path).takeIf { it.exists() }?.length()
        } ?: -1L
        if (videoBytes >= 0L) {
            dao.updateQueueResumeMeta(
                taskId = task.taskId,
                partialPath = task.partialFilePath,
                eTag = task.eTag,
                totalBytes = task.totalBytes,
                downloadedBytes = videoBytes
            )
        }
        val audioBytes = task.audioTempPath.takeIf { it.isNotBlank() }?.let { path ->
            File(path).takeIf { it.exists() }?.length()
        } ?: -1L
        if (audioBytes >= 0L) {
            dao.updateQueueAudioResumeMeta(
                taskId = task.taskId,
                audioTempPath = task.audioTempPath,
                audioETag = task.audioETag,
                audioTotalBytes = task.audioTotalBytes,
                audioDownloadedBytes = audioBytes
            )
        }
    }

    suspend fun markPaused(taskId: String) = withContext(Dispatchers.IO) {
        dao.getQueueTask(taskId)?.let { flushByteOffsetsToDb(it) }
        dao.updateQueueStatus(taskId, QueueStatus.PAUSED, null)
    }

    suspend fun markQueued(taskId: String) {
        dao.updateQueueStatus(taskId, QueueStatus.QUEUED, null)
    }

    suspend fun markFailed(taskId: String, message: String) {
        dao.updateQueueStatus(taskId, QueueStatus.FAILED, message.take(220))
    }

    suspend fun markCancelled(taskId: String, cleanPartialFiles: Boolean = true) = withContext(Dispatchers.IO) {
        val existing = dao.getQueueTask(taskId)
        if (cleanPartialFiles) {
            deleteTempArtifacts(
                taskId = taskId,
                partialPath = existing?.partialFilePath.orEmpty(),
                audioTempPath = existing?.audioTempPath.orEmpty(),
                isAppUpdate = existing?.isAppUpdate == true
            )
        }
        dao.updateQueueStatus(taskId, QueueStatus.CANCELLED, null)
    }

    suspend fun markCompleted(task: DownloadQueueEntity, saved: DownloadSavedResult) = withContext(Dispatchers.IO) {
        dao.markQueueCompleted(
            taskId = task.taskId,
            fileName = saved.fileName,
            uri = saved.playablePathOrUri,
            mimeType = saved.mimeType,
            sizeBytes = saved.sizeBytes
        )
        if (!task.isAppUpdate) {
            dao.insertDownload(
                DownloadRecordEntity(
                    url = task.url,
                    title = task.title,
                    platform = task.platform,
                    fileName = saved.fileName,
                    localUri = saved.playablePathOrUri,
                    mimeType = saved.mimeType,
                    sizeBytes = saved.sizeBytes,
                    status = "COMPLETED"
                )
            )
        }
    }

    suspend fun deleteTask(taskId: String) = withContext(Dispatchers.IO) {
        val existing = dao.getQueueTask(taskId)
        deleteTempArtifacts(
            taskId = taskId,
            partialPath = existing?.partialFilePath.orEmpty(),
            audioTempPath = existing?.audioTempPath.orEmpty(),
            isAppUpdate = existing?.isAppUpdate == true
        )
        dao.deleteQueueTask(taskId)
    }

    suspend fun clearFinished() = withContext(Dispatchers.IO) {
        dao.clearFinishedQueueTasks()
    }

    suspend fun verifySavedFilesExist() = withContext(Dispatchers.IO) {
        val completed = dao.getCompletedQueueTasks()
        val resolver = context.contentResolver
        completed.forEach { task ->
            val target = task.savedUri
            val exists = when {
                target.isBlank() -> false
                target.startsWith("content://") -> runCatching {
                    resolver.openAssetFileDescriptor(Uri.parse(target), "r")?.use { true } ?: false
                }.getOrDefault(false)
                else -> File(target.removePrefix("file://")).exists()
            }
            if (exists == task.fileMissing) {
                dao.updateQueueFileMissing(task.taskId, missing = !exists)
            }
        }
    }

    fun taskWorkDir(taskId: String): File {
        return File(context.filesDir, "omnikit_queue/$taskId").apply { mkdirs() }
    }

    private fun deleteTempArtifacts(
        taskId: String,
        partialPath: String,
        audioTempPath: String,
        isAppUpdate: Boolean
    ) {
        listOf(partialPath, audioTempPath).filter { it.isNotBlank() }.forEach { path ->
            runCatching {
                File(path).takeIf { it.exists() }?.delete()
                File("$path.multirange").takeIf { it.exists() }?.delete()
            }
        }
        if (!isAppUpdate) {
            runCatching {
                val dir = File(context.filesDir, "omnikit_queue/$taskId")
                if (dir.exists()) dir.deleteRecursively()
                // Clean any legacy cacheDir remnants
                val legacy = File(context.cacheDir, "omnikit_queue/$taskId")
                if (legacy.exists()) legacy.deleteRecursively()
            }
        }
    }
}
