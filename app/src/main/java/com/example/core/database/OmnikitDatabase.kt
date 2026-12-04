package com.example.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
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
        ToolUsageEntity::class,
        FavouriteToolEntity::class,
        RecentFileEntity::class,
        SearchHistoryEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class OmnikitDatabase : RoomDatabase() {
    abstract fun omnikitDao(): OmnikitDao
}
