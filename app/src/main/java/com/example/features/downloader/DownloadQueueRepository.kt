package com.example.features.downloader

import android.content.Context
import android.net.Uri
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.DownloadRecordEntity
import com.example.core.database.OmnikitDao
import com.example.core.database.QueueStatus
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

    suspend fun enqueue(
        metadata: FetchedMediaMetadata,
        option: MediaQualityOption
    ): DownloadQueueEntity = withContext(Dispatchers.IO) {
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val task = DownloadQueueEntity(
            taskId = taskId,
            url = option.directUrl ?: metadata.sourceUrl,
            title = metadata.title,
            platform = metadata.platform.label,
            formatId = option.id,
            formatLabel = option.label,
            formatSelector = option.formatSelector,
            outputContainer = option.outputContainer,
            isAudioOnly = option.isAudioOnly,
            audioBitrateKbps = option.audioBitrateKbps,
            isDirectFile = option.isDirectFile,
            status = QueueStatus.QUEUED,
            progressPercent = -1,
            downloadedBytes = 0L,
            totalBytes = option.approxSizeBytes.takeIf { it > 0L } ?: -1L,
            thumbnailUrl = metadata.thumbnailUrl.orEmpty(),
            createdAt = now,
            updatedAt = now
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

    suspend fun updateResumeMeta(taskId: String, partialPath: String, eTag: String, totalBytes: Long) {
        dao.updateQueueResumeMeta(taskId, partialPath, eTag, totalBytes)
    }

    suspend fun markPaused(taskId: String) {
        dao.updateQueueStatus(taskId, QueueStatus.PAUSED, null)
    }

    suspend fun markQueued(taskId: String) {
        dao.updateQueueStatus(taskId, QueueStatus.QUEUED, null)
    }

    suspend fun markFailed(taskId: String, message: String) {
        dao.updateQueueStatus(taskId, QueueStatus.FAILED, message.take(200))
    }

    suspend fun markCancelled(taskId: String, cleanPartialFiles: Boolean = true) = withContext(Dispatchers.IO) {
        val existing = dao.getQueueTask(taskId)
        if (cleanPartialFiles) {
            deleteTempArtifacts(taskId, existing?.partialFilePath.orEmpty())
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
        // Mirror completed task into download_records history for Stats/History continuity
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

    suspend fun deleteTask(taskId: String) = withContext(Dispatchers.IO) {
        val existing = dao.getQueueTask(taskId)
        deleteTempArtifacts(taskId, existing?.partialFilePath.orEmpty())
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
        return File(context.cacheDir, "omnikit_queue/$taskId").apply { mkdirs() }
    }

    private fun deleteTempArtifacts(taskId: String, partialPath: String) {
        runCatching {
            if (partialPath.isNotBlank()) {
                val p = File(partialPath)
                if (p.exists()) p.delete()
                val ariaFile = File("$partialPath.aria2")
                if (ariaFile.exists()) ariaFile.delete()
            }
        }
        runCatching {
            val dir = File(context.cacheDir, "omnikit_queue/$taskId")
            if (dir.exists()) dir.deleteRecursively()
        }
    }
}
