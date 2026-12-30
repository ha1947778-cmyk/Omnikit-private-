package com.example.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface OmnikitDao {
    // Downloads
    @Query("SELECT * FROM download_records ORDER BY createdAt DESC")
    fun observeDownloads(): Flow<List<DownloadRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownload(record: DownloadRecordEntity): Long

    @Query("DELETE FROM download_records WHERE id = :id")
    suspend fun deleteDownload(id: Long)

    @Query("DELETE FROM download_records")
    suspend fun clearDownloads()

    @Query("DELETE FROM download_records WHERE createdAt < :cutoffMillis")
    suspend fun pruneDownloadsBefore(cutoffMillis: Long)

    // Persistent Download Queue
    @Query("SELECT * FROM download_queue ORDER BY createdAt DESC")
    fun observeQueue(): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue WHERE taskId = :taskId LIMIT 1")
    suspend fun getQueueTask(taskId: String): DownloadQueueEntity?

    @Query(
        "SELECT * FROM download_queue WHERE status IN ('QUEUED', 'PREPARING', 'DOWNLOADING', 'MERGING') " +
            "ORDER BY isAppUpdate DESC, createdAt ASC"
    )
    suspend fun getActiveQueueTasks(): List<DownloadQueueEntity>

    @Query("SELECT * FROM download_queue WHERE status = 'PAUSED_BY_UPDATE' ORDER BY createdAt ASC")
    suspend fun getPausedByUpdateTasks(): List<DownloadQueueEntity>

    @Query(
        "SELECT * FROM download_queue WHERE isAppUpdate = 1 " +
            "AND status IN ('QUEUED', 'PREPARING', 'DOWNLOADING', 'PAUSED', 'COMPLETED') " +
            "ORDER BY updatedAt DESC LIMIT 1"
    )
    suspend fun getLatestAppUpdateTask(): DownloadQueueEntity?

    @Query("SELECT * FROM download_queue WHERE status = 'COMPLETED'")
    suspend fun getCompletedQueueTasks(): List<DownloadQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQueueTask(task: DownloadQueueEntity)

    @Query(
        "UPDATE download_queue SET status = :status, progressPercent = :progressPercent, " +
            "downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "speedText = :speedText, etaText = :etaText, updatedAt = :updatedAt " +
            "WHERE taskId = :taskId"
    )
    suspend fun updateQueueProgress(
        taskId: String,
        status: String,
        progressPercent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        speedText: String,
        etaText: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue SET partialFilePath = :partialPath, eTag = :eTag, " +
            "totalBytes = CASE WHEN :totalBytes > 0 THEN :totalBytes ELSE totalBytes END, " +
            "downloadedBytes = CASE WHEN :downloadedBytes >= 0 THEN :downloadedBytes ELSE downloadedBytes END, " +
            "updatedAt = :updatedAt WHERE taskId = :taskId"
    )
    suspend fun updateQueueResumeMeta(
        taskId: String,
        partialPath: String,
        eTag: String,
        totalBytes: Long,
        downloadedBytes: Long = -1L,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue SET audioTempPath = :audioTempPath, audioETag = :audioETag, " +
            "audioTotalBytes = CASE WHEN :audioTotalBytes > 0 THEN :audioTotalBytes ELSE audioTotalBytes END, " +
            "audioDownloadedBytes = CASE WHEN :audioDownloadedBytes >= 0 THEN :audioDownloadedBytes ELSE audioDownloadedBytes END, " +
            "updatedAt = :updatedAt WHERE taskId = :taskId"
    )
    suspend fun updateQueueAudioResumeMeta(
        taskId: String,
        audioTempPath: String,
        audioETag: String,
        audioTotalBytes: Long,
        audioDownloadedBytes: Long = -1L,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue SET resolvedUrl = :resolvedUrl, audioUrl = :audioUrl, " +
            "eTag = :eTag, audioETag = :audioETag, acceptRanges = :acceptRanges, " +
            "needsRefetchOnResume = 0, updatedAt = :updatedAt WHERE taskId = :taskId"
    )
    suspend fun updateQueueUrlsAndETag(
        taskId: String,
        resolvedUrl: String,
        audioUrl: String,
        eTag: String,
        audioETag: String,
        acceptRanges: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue SET status = :status, errorMessage = :errorMessage, " +
            "speedText = '', etaText = '', updatedAt = :updatedAt WHERE taskId = :taskId"
    )
    suspend fun updateQueueStatus(
        taskId: String,
        status: String,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_queue SET status = 'PAUSED_BY_UPDATE', speedText = '', etaText = '', " +
            "errorMessage = 'Paused automatically for app update', updatedAt = :updatedAt " +
            "WHERE isAppUpdate = 0 AND taskId != :excludeTaskId " +
            "AND status IN ('QUEUED', 'PREPARING', 'DOWNLOADING', 'MERGING')"
    )
    suspend fun pauseAllActiveMediaForUpdate(
        excludeTaskId: String = "",
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        "UPDATE download_queue SET status = 'QUEUED', errorMessage = NULL, " +
            "needsRefetchOnResume = 1, updatedAt = :updatedAt " +
            "WHERE status = 'PAUSED_BY_UPDATE'"
    )
    suspend fun requeuePausedByUpdateTasks(
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        "UPDATE download_queue SET status = 'COMPLETED', progressPercent = 100, " +
            "downloadedBytes = :sizeBytes, totalBytes = :sizeBytes, " +
            "savedFileName = :fileName, savedUri = :uri, savedMimeType = :mimeType, " +
            "speedText = '', etaText = '', errorMessage = NULL, fileMissing = 0, " +
            "partialFilePath = '', audioTempPath = '', updatedAt = :updatedAt WHERE taskId = :taskId"
    )
    suspend fun markQueueCompleted(
        taskId: String,
        fileName: String,
        uri: String,
        mimeType: String,
        sizeBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_queue SET fileMissing = :missing, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun updateQueueFileMissing(
        taskId: String,
        missing: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM download_queue WHERE taskId = :taskId")
    suspend fun deleteQueueTask(taskId: String)

    @Query("DELETE FROM download_queue WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinishedQueueTasks()

    // Tool Usage
    @Query("SELECT * FROM tool_usage ORDER BY usedAt DESC LIMIT 100")
    fun observeToolUsage(): Flow<List<ToolUsageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertToolUsage(usage: ToolUsageEntity)

    @Query("DELETE FROM tool_usage WHERE id = :id")
    suspend fun deleteToolUsage(id: Long)

    @Query("DELETE FROM tool_usage")
    suspend fun clearToolUsage()

    @Query("DELETE FROM tool_usage WHERE usedAt < :cutoffMillis")
    suspend fun pruneToolUsageBefore(cutoffMillis: Long)

    // Favourites
    @Query("SELECT * FROM favourite_tools ORDER BY pinnedAt DESC")
    fun observeFavourites(): Flow<List<FavouriteToolEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavourite(favourite: FavouriteToolEntity)

    @Query("DELETE FROM favourite_tools WHERE toolId = :toolId")
    suspend fun removeFavourite(toolId: String)

    // Recent Files
    @Query("SELECT * FROM recent_files ORDER BY createdAt DESC LIMIT 50")
    fun observeRecentFiles(): Flow<List<RecentFileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecentFile(file: RecentFileEntity)

    @Query("DELETE FROM recent_files WHERE id = :id")
    suspend fun deleteRecentFile(id: Long)

    @Query("DELETE FROM recent_files")
    suspend fun clearRecentFiles()

    @Query("DELETE FROM recent_files WHERE createdAt < :cutoffMillis")
    suspend fun pruneRecentFilesBefore(cutoffMillis: Long)

    // Search History
    @Query("SELECT * FROM search_history ORDER BY searchedAt DESC LIMIT 12")
    fun observeSearchHistory(): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSearchQuery(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE `query` = :query")
    suspend fun deleteSearchQuery(query: String)

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()
}

@Database(
    entities = [
        DownloadRecordEntity::class,
        DownloadQueueEntity::class,
        ToolUsageEntity::class,
        FavouriteToolEntity::class,
        RecentFileEntity::class,
        SearchHistoryEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class OmnikitDatabase : RoomDatabase() {
    abstract fun omnikitDao(): OmnikitDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_queue` (
                        `taskId` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `formatId` TEXT NOT NULL,
                        `formatLabel` TEXT NOT NULL,
                        `formatSelector` TEXT NOT NULL,
                        `outputContainer` TEXT NOT NULL,
                        `isAudioOnly` INTEGER NOT NULL,
                        `audioBitrateKbps` INTEGER NOT NULL,
                        `isDirectFile` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `progressPercent` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `speedText` TEXT NOT NULL,
                        `etaText` TEXT NOT NULL,
                        `eTag` TEXT NOT NULL,
                        `partialFilePath` TEXT NOT NULL,
                        `savedFileName` TEXT NOT NULL,
                        `savedUri` TEXT NOT NULL,
                        `savedMimeType` TEXT NOT NULL,
                        `thumbnailUrl` TEXT NOT NULL,
                        `errorMessage` TEXT,
                        `fileMissing` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`taskId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `resolvedUrl` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `audioUrl` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `audioTempPath` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `audioDownloadedBytes` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `audioTotalBytes` INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `audioETag` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `acceptRanges` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `isAppUpdate` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `expectedSha256` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `targetVersionCode` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `targetVersionName` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `download_queue` ADD COLUMN `needsRefetchOnResume` INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
