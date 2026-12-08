package com.example.analytics

import android.util.Log
import com.example.BuildConfig
import com.example.core.network.AnalyticsEventPayload
import com.example.core.network.OwnerAnalyticsApiService
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

/**
 * Pseudonymous privacy-preserving analytics tracker with client-side deduplication.
 * Never collects PII, IMEI, MAC, or device fingerprints.
 */
class AnalyticsTracker(
    private val preferencesRepository: UserPreferencesRepository,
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
    }
}
