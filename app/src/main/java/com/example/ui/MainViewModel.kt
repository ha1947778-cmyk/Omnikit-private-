package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.analytics.AnalyticsTracker
import com.example.core.preferences.ThemeMode
import com.example.core.preferences.UserPreferences
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import com.example.data.repository.OmnikitRepository
import com.example.updater.ApkUpdateManager
import com.example.updater.UpdateCheckResult
import com.example.updater.UpdateManifest
import com.example.updater.UpdateNotificationHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    private val repository: OmnikitRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val analyticsTracker: AnalyticsTracker,
    private val apkUpdateManager: ApkUpdateManager? = null,
    private val appContext: Context? = null
) : ViewModel() {

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UserPreferences())

    private val _pendingUpdate = MutableStateFlow<UpdateManifest?>(null)
    val pendingUpdate: StateFlow<UpdateManifest?> = _pendingUpdate.asStateFlow()

    init {
        viewModelScope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            repository.applyRetentionPolicy(prefs.retentionDays)
            analyticsTracker.trackEvent("session_start")

            val manifestUrl = SecurityUtils.sanitizeHttpsUrl(prefs.updateManifestUrl)
                ?: SecurityUtils.sanitizeHttpsUrl(BuildConfig.OMNIKIT_UPDATE_MANIFEST_URL)
            if (manifestUrl != null && apkUpdateManager != null) {
                val result = apkUpdateManager.checkForUpdate(manifestUrl)
                if (result is UpdateCheckResult.UpdateAvailable) {
                    applyAvailableUpdate(result.manifest)
                }
            }
        }
    }

    private suspend fun applyAvailableUpdate(manifest: UpdateManifest) {
        val currentPending = _pendingUpdate.value
        if (currentPending == null || manifest.versionCode >= currentPending.versionCode) {
            _pendingUpdate.value = manifest
        }
        if (appContext != null) {
            val lastNotified = preferencesRepository.preferencesFlow.first()
                .lastNotifiedUpdateVersionCode
            if (lastNotified < manifest.versionCode) {
                preferencesRepository.setLastNotifiedUpdateVersionCode(manifest.versionCode)
                UpdateNotificationHelper.showUpdateAvailableNotification(
                    context = appContext,
                    manifest = manifest
                )
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        preferencesRepository.setThemeMode(mode)
    }
}
