package com.example.owner

import com.example.core.network.DailyTrendPoint
import com.example.core.network.MonthlyTrendPoint
import com.example.core.network.OwnerAnalyticsApiService
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.OperationType
import com.example.core.security.SecurityUtils
import com.example.core.security.handleFirestoreError
import com.example.data.models.OwnerAnalyticsSummary
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class PublishedReleaseInfo(
    val versionCode: Long,
    val versionName: String,
    val minimumSupportedVersion: Long,
    val apkUrl: String,
    val sha256: String,
    val mandatory: Boolean,
    val releaseNotes: String,
    val updatedAtLabel: String
)

data class OwnerDashboardData(
    val activeUsers24h: Long,
    val activeUsers30d: Long,
    val totalInstallations: Long,
    val totalApkDownloads: Long,
    val totalMediaDownloads: Long,
    val dailyTrend: List<DailyTrendPoint>,
    val monthlyTrend: List<MonthlyTrendPoint>,
    val sourceLabel: String,
    val lastUpdatedLabel: String
)

class OwnerRepository(
    private val firestore: FirebaseFirestore? = null,
    private val auth: FirebaseAuth? = null,
    private val analyticsApi: OwnerAnalyticsApiService,
    private val preferencesRepository: UserPreferencesRepository
) {
    /**
     * Checks server-enforced owner authorization.
     * Security is strictly enforced by Firestore Security Rules (`isAdmin()`) and/or backend JWT verification.
     * Ordinary users receive PERMISSION_DENIED on the backend and never pass this check.
     */
    suspend fun verifyOwnerAuthorization(): Boolean {
        val db = firestore ?: return false
        auth?.currentUser ?: return false
        return try {
            // Query owner-restricted collection directly; Firestore rules enforce isAdmin() on the server.
            db.collection("owner_analytics_summary")
                .limit(1)
                .get()
                .await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                handleFirestoreError(e, OperationType.LIST, "owner_analytics_summary")
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchLatestPublishedRelease(): Result<PublishedReleaseInfo?> {
        val db = firestore
        if (auth?.currentUser == null || db == null) {
            return Result.failure(IllegalStateException("Owner authentication required."))
        }
        return try {
            val snap = db.collection("app_releases")
                .document("latest")
                .get()
                .await()
            if (!snap.exists()) {
                return Result.success(null)
            }
            val updatedDate = snap.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.toDate()
            val updatedLabel = updatedDate?.let {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(it)
            } ?: "Just now"

            Result.success(
                PublishedReleaseInfo(
                    versionCode = (snap.get("versionCode") as? Number)?.toLong() ?: 1L,
                    versionName = snap.getString("versionName").orEmpty(),
                    minimumSupportedVersion = (snap.get("minimumSupportedVersion") as? Number)?.toLong() ?: 1L,
                    apkUrl = snap.getString("apkUrl").orEmpty(),
                    sha256 = snap.getString("sha256").orEmpty(),
                    mandatory = snap.getBoolean("mandatory") ?: false,
                    releaseNotes = snap.getString("releaseNotes").orEmpty(),
                    updatedAtLabel = updatedLabel
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "app_releases/latest")
            Result.failure(e)
        }
    }

    suspend fun publishAppRelease(
        versionCode: Long,
        versionName: String,
        minimumSupportedVersion: Long,
        apkUrl: String,
        sha256: String,
        mandatory: Boolean,
        releaseNotes: String
    ): Result<PublishedReleaseInfo> {
        val db = firestore
        if (auth?.currentUser == null || db == null) {
            return Result.failure(IllegalStateException("Owner authentication required."))
        }
        val cleanName = versionName.trim()
        val safeUrl = SecurityUtils.sanitizeHttpsUrl(apkUrl)
        val cleanSha = sha256.trim().lowercase()
        val cleanNotes = releaseNotes.trim().take(1000)

        if (versionCode !in 1L..1_000_000L) {
            return Result.failure(IllegalArgumentException("Version code must be between 1 and 1,000,000."))
        }
        if (cleanName.isEmpty() || cleanName.length > 32) {
            return Result.failure(IllegalArgumentException("Version name must be 1 to 32 characters."))
        }
        if (minimumSupportedVersion !in 1L..versionCode) {
            return Result.failure(IllegalArgumentException("Minimum supported version must be between 1 and $versionCode."))
        }
        if (safeUrl == null || safeUrl.length !in 12..1024) {
            return Result.failure(IllegalArgumentException("APK URL must be a valid https:// URL (12-1024 chars)."))
        }
        if (!SecurityUtils.isValidSha256Hex(cleanSha)) {
            return Result.failure(IllegalArgumentException("SHA-256 checksum must be exactly 64 hex characters."))
        }

        return try {
            val payload = mapOf(
                "versionCode" to versionCode,
                "versionName" to cleanName,
                "minimumSupportedVersion" to minimumSupportedVersion,
                "packageId" to "com.aistudio.omnikit.vqmzrt",
                "apkUrl" to safeUrl,
                "sha256" to cleanSha,
                "mandatory" to mandatory,
                "releaseNotes" to cleanNotes,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("app_releases")
                .document("latest")
                .set(payload)
                .await()

            Result.success(
                PublishedReleaseInfo(
                    versionCode = versionCode,
                    versionName = cleanName,
                    minimumSupportedVersion = minimumSupportedVersion,
                    apkUrl = safeUrl,
                    sha256 = cleanSha,
                    mandatory = mandatory,
                    releaseNotes = cleanNotes,
                    updatedAtLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "app_releases/latest")
            Result.failure(e)
        }
    }

    suspend fun fetchOwnerAnalytics(rangeDays: Int): Result<OwnerDashboardData> {
        val user = auth?.currentUser
            ?: return Result.failure(IllegalStateException("Owner authentication required."))

        val prefs = preferencesRepository.preferencesFlow.first()
        val backendUrl = SecurityUtils.sanitizeHttpsUrl(prefs.analyticsBackendUrl)

        // 1. Prefer dedicated HTTPS Analytics Backend if configured
        if (backendUrl != null) {
            return try {
                val idToken = user.getIdToken(false).await().token
                    ?: return Result.failure(IllegalStateException("Unable to obtain authentication token."))
                val url = backendUrl.trimEnd('/') + "/api/v1/owner/analytics"
                val response = analyticsApi.fetchOwnerAnalytics(
                    url = url,
                    bearerToken = "Bearer $idToken",
                    rangeDays = rangeDays
                )
                Result.success(
                    OwnerDashboardData(
                        activeUsers24h = response.activeUsers24h.toLong(),
                        activeUsers30d = response.activeUsers30d.toLong(),
                        totalInstallations = response.totalInstallations.toLong(),
                        totalApkDownloads = response.totalApkDownloads.toLong(),
                        totalMediaDownloads = response.totalMediaDownloads.toLong(),
                        dailyTrend = response.dailyTrend,
                        monthlyTrend = response.monthlyTrend,
                        sourceLabel = "HTTPS Analytics Backend",
                        lastUpdatedLabel = response.updatedAtIso.ifBlank {
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                        }
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(
                    IllegalStateException(
                        "Analytics backend unavailable: ${e.localizedMessage ?: "Connection failed"}"
                    )
                )
            }
        }

        // 2. Fallback to live Firestore owner-only collections (never fabricated!)
        val db = firestore
            ?: return Result.failure(IllegalStateException("Cloud database not configured."))
        return try {
            val summarySnap = db.collection("owner_analytics_summary")
                .document("overview")
                .get()
                .await()

            val telemetrySnap = db.collection("telemetry_events")
                .limit(500)
                .get()
                .await()

            val now = System.currentTimeMillis()
            val cutoff24h = now - TimeUnit.HOURS.toMillis(24)
            val cutoff30d = now - TimeUnit.DAYS.toMillis(30)
            val cutoffRange = now - TimeUnit.DAYS.toMillis(rangeDays.toLong())

            val installSetAll = mutableSetOf<String>()
            val installSet24h = mutableSetOf<String>()
            val installSet30d = mutableSetOf<String>()
            var apkDownloads = 0L
            var mediaDownloads = 0L
            val dayBuckets = linkedMapOf<String, Pair<MutableSet<String>, Int>>()
            val dayFormat = SimpleDateFormat("MM-dd", Locale.US)

            for (doc in telemetrySnap.documents) {
                val installId = doc.getString("installId").orEmpty()
                val eventType = doc.getString("eventType").orEmpty()
                val ts = doc.getTimestamp("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    ?.toDate()?.time ?: 0L
                if (installId.isNotBlank()) {
                    installSetAll.add(installId)
                    if (ts >= cutoff24h && (eventType == "session_start" || eventType == "heartbeat" || eventType == "tool_use")) {
                        installSet24h.add(installId)
                    }
                    if (ts >= cutoff30d && (eventType == "session_start" || eventType == "heartbeat" || eventType == "tool_use")) {
                        installSet30d.add(installId)
                    }
                }
                if (eventType == "apk_download") apkDownloads++
                if (ts >= cutoffRange && ts > 0L && installId.isNotBlank()) {
                    val key = dayFormat.format(Date(ts))
                    val bucket = dayBuckets.getOrPut(key) { mutableSetOf<String>() to 0 }
                    val newApk = if (eventType == "apk_download") bucket.second + 1 else bucket.second
                    bucket.first.add(installId)
                    dayBuckets[key] = bucket.first to newApk
                }
            }

            val summary = summarySnap.toObject(
                OwnerAnalyticsSummary::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )

            val active24 = maxOf(summary?.activeUsers24h ?: 0L, installSet24h.size.toLong())
            val active30 = maxOf(summary?.activeUsers30d ?: 0L, installSet30d.size.toLong())
            val totalInstalls = maxOf(summary?.totalInstallations ?: 0L, installSetAll.size.toLong())
            val totalApk = maxOf(summary?.totalApkDownloads ?: 0L, apkDownloads)
            val totalMedia = summary?.totalMediaDownloads ?: mediaDownloads

            val dailyPoints = dayBuckets.entries.map { (day, pair) ->
                DailyTrendPoint(
                    date = day,
                    activeUsers = pair.first.size,
                    apkDownloads = pair.second
                )
            }

            val updatedAtStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

            Result.success(
                OwnerDashboardData(
                    activeUsers24h = active24,
                    activeUsers30d = active30,
                    totalInstallations = totalInstalls,
                    totalApkDownloads = totalApk,
                    totalMediaDownloads = totalMedia,
                    dailyTrend = dailyPoints,
                    monthlyTrend = emptyList(),
                    sourceLabel = "Firebase Owner Store (Verified)",
                    lastUpdatedLabel = updatedAtStr
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "owner_analytics_summary/overview")
            Result.failure(e)
        }
    }
}
