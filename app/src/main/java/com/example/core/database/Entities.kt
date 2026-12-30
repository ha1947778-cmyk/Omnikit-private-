package com.example.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "download_records")
data class DownloadRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val url: String,
    val title: String,
    val platform: String,
    val fileName: String,
    val localUri: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val status: String, // COMPLETED, FAILED, CANCELLED, IN_PROGRESS
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "download_queue")
data class DownloadQueueEntity(
    @PrimaryKey val taskId: String,
    val url: String,
    val title: String,
    val platform: String,
    val formatId: String,
    val formatLabel: String,
    val formatSelector: String,
    val outputContainer: String,
    val isAudioOnly: Boolean = false,
    val audioBitrateKbps: Int = 0,
    val isDirectFile: Boolean = false,
    val status: String = QueueStatus.QUEUED,
    val progressPercent: Int = -1, // -1 = indeterminate until real progress arrives
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedText: String = "",
    val etaText: String = "",
    val eTag: String = "",
    val partialFilePath: String = "",
    val savedFileName: String = "",
    val savedUri: String = "",
    val savedMimeType: String = "",
    val thumbnailUrl: String = "",
    val errorMessage: String? = null,
    val fileMissing: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    // v3 columns for fast hybrid streams, MediaMuxer merging, and update-safe APK tasks
    val resolvedUrl: String = "",
    val audioUrl: String = "",
    val audioTempPath: String = "",
    val audioDownloadedBytes: Long = 0L,
    val audioTotalBytes: Long = -1L,
    val audioETag: String = "",
    val acceptRanges: Boolean = false,
    val isAppUpdate: Boolean = false,
    val expectedSha256: String = "",
    val targetVersionCode: Long = 0L,
    val targetVersionName: String = "",
    val needsRefetchOnResume: Boolean = false
)

object QueueStatus {
    const val QUEUED = "QUEUED"
    const val PREPARING = "PREPARING"
    const val DOWNLOADING = "DOWNLOADING"
    const val MERGING = "MERGING"
    const val PAUSED = "PAUSED"
    const val PAUSED_BY_UPDATE = "PAUSED_BY_UPDATE"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"
}

@Entity(tableName = "tool_usage")
data class ToolUsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val toolId: String,
    val toolName: String,
    val category: String,
    val summary: String = "",
    val usedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "favourite_tools")
data class FavouriteToolEntity(
    @PrimaryKey val toolId: String,
    val pinnedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "recent_files")
data class RecentFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileName: String,
    val uriString: String,
    val fileType: String,
    val sizeBytes: Long = 0L,
    val toolSource: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val searchedAt: Long = System.currentTimeMillis()
)
