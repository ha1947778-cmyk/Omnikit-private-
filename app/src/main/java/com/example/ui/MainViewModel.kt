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
import com.example.owner.OwnerRepository
import com.example.updater.ApkUpdateManager
import com.example.updater.UpdateCheckResult
import com.example.updater.UpdateManifest
import com.example.updater.UpdateNotificationHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    private val repository: OmnikitRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val analyticsTracker: AnalyticsTracker,
    private val ownerRepository: OwnerRepository,
    private val auth: FirebaseAuth? = null,
    private val apkUpdateManager: ApkUpdateManager? = null,
    private val firestore: FirebaseFirestore? = null,
    private val appContext: Context? = null
) : ViewModel() {

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UserPreferences())

    val currentUser: StateFlow<FirebaseUser?> = (auth?.authStateFlow() ?: flowOf(null))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), auth?.currentUser)

    private val _isOwnerAuthorized = MutableStateFlow(false)
    val isOwnerAuthorized: StateFlow<Boolean> = _isOwnerAuthorized.asStateFlow()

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
        viewModelScope.launch {
            currentUser.collectLatest { user ->
                if (user == null) {
                    _isOwnerAuthorized.value = false
                    return@collectLatest
                }
                _isOwnerAuthorized.value = ownerRepository.verifyOwnerAuthorization()

                val mgr = apkUpdateManager
                val db = firestore
                if (mgr != null && db != null) {
                    mgr.observeLatestRelease(db)
                        .catch { error ->
                            val firestoreErr = generateSequence(error) { it.cause }
                                .filterIsInstance<FirebaseFirestoreException>()
                                .firstOrNull()
                            if (error is CancellationException && firestoreErr == null) {
                                throw error
                            }
                            emit(null)
                        }
                        .collect { manifest ->
                            if (manifest != null) {
                                applyAvailableUpdate(manifest)
                            }
                        }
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

    fun refreshOwnerStatus() {
        viewModelScope.launch {
            _isOwnerAuthorized.value = if (auth?.currentUser != null) {
                ownerRepository.verifyOwnerAuthorization()
            } else {
                false
            }
        }
    }
}
