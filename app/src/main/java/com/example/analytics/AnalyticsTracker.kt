package com.example.analytics

import android.util.Log
import com.example.BuildConfig
import com.example.core.network.AnalyticsEventPayload
import com.example.core.network.OwnerAnalyticsApiService
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.OperationType
import com.example.core.security.SecurityUtils
import com.example.core.security.handleFirestoreError
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

/**
 * Pseudonymous privacy-preserving analytics tracker with client-side deduplication.
 * Never collects PII, IMEI, MAC, or device fingerprints.
 */
class AnalyticsTracker(
    private val preferencesRepository: UserPreferencesRepository,
    private val firestore: FirebaseFirestore? = null,
    private val auth: FirebaseAuth? = null,
    private val analyticsApi: OwnerAnalyticsApiService
) {
    private val sentDeduplicationKeys = ConcurrentHashMap<String, Long>()

    fun shouldSendEvent(dedupKey: String, nowMillis: Long = System.currentTimeMillis(), windowMillis: Long = 300_000L): Boolean {
        val lastSent = sentDeduplicationKeys[dedupKey]
        if (lastSent != null && (nowMillis - lastSent) < windowMillis) {
            return false
        }
        sentDeduplicationKeys[dedupKey] = nowMillis
        return true
    }

    suspend fun trackEvent(
        eventType: String,
        dedupBucketKey: String = eventType
    ) {
        if (!shouldSendEvent("${eventType}_$dedupBucketKey")) return
        val installId = preferencesRepository.getOrCreateInstallId()
        val prefs = preferencesRepository.preferencesFlow.first()

        // 1. Optional configurable HTTPS Analytics Backend (pseudonymous, no PII)
        val endpointBase = SecurityUtils.sanitizeHttpsUrl(prefs.analyticsBackendUrl)
        if (endpointBase != null) {
            try {
                val url = endpointBase.trimEnd('/') + "/api/v1/analytics/events"
                analyticsApi.sendEvent(
                    url = url,
                    payload = AnalyticsEventPayload(
                        installId = installId,
                        eventType = eventType,
                        appVersionCode = BuildConfig.VERSION_CODE,
                        eventKey = "${installId}_${eventType}_${System.currentTimeMillis() / 60_000L}"
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OmnikitAnalytics", "HTTPS analytics endpoint unreachable: ${e.message}")
            }
        }

        // 2. Authenticated Firestore telemetry event (only when user is signed in)
        val uid = auth?.currentUser?.uid ?: return
        val db = firestore ?: return
        val eventId = "evt_${System.currentTimeMillis()}_${installId.takeLast(8)}"
        val path = "telemetry_events/$eventId"
        try {
            val payload = mapOf(
                "userId" to uid,
                "installId" to installId.take(64),
                "eventType" to eventType,
                "appVersionCode" to BuildConfig.VERSION_CODE,
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("telemetry_events").document(eventId).set(payload).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
        }
    }
}
