package com.example.data.repository

import com.example.core.database.DownloadRecordEntity
import com.example.core.database.FavouriteToolEntity
import com.example.core.database.OmnikitDao
import com.example.core.database.RecentFileEntity
import com.example.core.database.SearchHistoryEntity
import com.example.core.database.ToolUsageEntity
import com.example.core.security.OperationType
import com.example.core.security.handleFirestoreError
import com.example.data.models.OmnikitTool
import com.example.data.models.ToolCatalog
import com.example.data.models.UserBookmark
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

class OmnikitRepository(
    private val dao: OmnikitDao,
    private val firestore: FirebaseFirestore? = null,
    private val auth: FirebaseAuth? = null
) {
    fun observeDownloads(): Flow<List<DownloadRecordEntity>> = dao.observeDownloads()
    fun observeToolUsage(): Flow<List<ToolUsageEntity>> = dao.observeToolUsage()
    fun observeFavourites(): Flow<List<FavouriteToolEntity>> = dao.observeFavourites()
    fun observeRecentFiles(): Flow<List<RecentFileEntity>> = dao.observeRecentFiles()
    fun observeSearchHistory(): Flow<List<SearchHistoryEntity>> = dao.observeSearchHistory()

    suspend fun recordDownload(record: DownloadRecordEntity): Long {
        return dao.insertDownload(record)
    }

    suspend fun deleteDownload(id: Long) {
        dao.deleteDownload(id)
    }

    suspend fun clearDownloads() {
        dao.clearDownloads()
    }

    suspend fun recordToolUsage(tool: OmnikitTool, summary: String = "") {
        dao.insertToolUsage(
            ToolUsageEntity(
                toolId = tool.id,
                toolName = tool.titleEn,
                category = tool.category.titleEn,
                summary = summary
            )
        )
    }

    suspend fun deleteToolUsage(id: Long) {
        dao.deleteToolUsage(id)
    }

    suspend fun clearToolUsage() {
        dao.clearToolUsage()
    }

    suspend fun toggleFavourite(tool: OmnikitTool, currentlyFavourite: Boolean) {
        if (currentlyFavourite) {
            dao.removeFavourite(tool.id)
            syncRemoveBookmarkFromCloud(tool.id)
        } else {
            dao.upsertFavourite(FavouriteToolEntity(toolId = tool.id))
            syncSaveBookmarkToCloud(tool)
        }
    }

    suspend fun recordRecentFile(
        fileName: String,
        uriString: String,
        fileType: String,
        sizeBytes: Long,
        toolSource: String
    ) {
        dao.insertRecentFile(
            RecentFileEntity(
                fileName = fileName,
                uriString = uriString,
                fileType = fileType,
                sizeBytes = sizeBytes,
                toolSource = toolSource
            )
        )
    }

    suspend fun deleteRecentFile(id: Long) {
        dao.deleteRecentFile(id)
    }

    suspend fun clearRecentFiles() {
        dao.clearRecentFiles()
    }

    suspend fun saveSearchQuery(query: String) {
        val cleaned = query.trim()
        if (cleaned.length >= 2) {
            dao.upsertSearchQuery(SearchHistoryEntity(query = cleaned))
        }
    }

    suspend fun deleteSearchQuery(query: String) {
        dao.deleteSearchQuery(query)
    }

    suspend fun clearSearchHistory() {
        dao.clearSearchHistory()
    }

    suspend fun applyRetentionPolicy(retentionDays: Int) {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays.toLong())
        dao.pruneDownloadsBefore(cutoff)
        dao.pruneToolUsageBefore(cutoff)
        dao.pruneRecentFilesBefore(cutoff)
    }

    suspend fun clearAllHistory() {
        dao.clearDownloads()
        dao.clearToolUsage()
        dao.clearRecentFiles()
        dao.clearSearchHistory()
    }

    fun observeCloudBookmarks(userId: String): Flow<List<UserBookmark>> = flow {
        val db = firestore
        if (userId.isBlank() || db == null) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$userId/bookmarks"
        emitAll(
            db.collection("users").document(userId).collection("bookmarks")
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        UserBookmark::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth?.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    private suspend fun syncSaveBookmarkToCloud(tool: OmnikitTool): Result<Unit> {
        val uid = auth?.currentUser?.uid ?: return Result.success(Unit)
        val db = firestore ?: return Result.success(Unit)
        val docId = "bm_${tool.id}"
        val path = "users/$uid/bookmarks/$docId"
        return try {
            val payload = mapOf(
                "userId" to uid,
                "toolId" to tool.id.take(64),
                "label" to tool.titleEn.take(80),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid)
                .collection("bookmarks").document(docId)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    private suspend fun syncRemoveBookmarkFromCloud(toolId: String): Result<Unit> {
        val uid = auth?.currentUser?.uid ?: return Result.success(Unit)
        val db = firestore ?: return Result.success(Unit)
        val docId = "bm_$toolId"
        val path = "users/$uid/bookmarks/$docId"
        return try {
            db.collection("users").document(uid)
                .collection("bookmarks").document(docId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun getToolById(toolId: String): OmnikitTool? = ToolCatalog.allTools.find { it.id == toolId }
}
