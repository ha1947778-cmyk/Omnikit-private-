package com.example.features.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.analytics.AnalyticsTracker
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import com.example.updater.ApkUpdateManager
import com.example.updater.UpdateCheckResult
import com.example.updater.UpdateDownloadProgress
import com.example.updater.UpdateManifest
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data object SignInRequired : UpdateUiState
    data class Available(val manifest: UpdateManifest) : UpdateUiState
    data class Downloading(val manifest: UpdateManifest, val bytesDownloaded: Long, val totalBytes: Long) : UpdateUiState
    data class ReadyToInstall(val manifest: UpdateManifest, val apkPath: String, val needsPermission: Boolean) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

class SettingsViewModel(
    private val updateManager: ApkUpdateManager,
    private val preferencesRepository: UserPreferencesRepository,
    private val analyticsTracker: AnalyticsTracker,
    private val firestore: FirebaseFirestore? = null,
    private val auth: FirebaseAuth? = null
) : ViewModel() {

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private var downloadJob: Job? = null
    private var readyApkFile: java.io.File? = null

    fun presentAvailableUpdate(manifest: UpdateManifest?) {
        if (manifest != null) {
            val current = _updateState.value
            if (current !is UpdateUiState.Downloading && current !is UpdateUiState.ReadyToInstall) {
                _updateState.value = UpdateUiState.Available(manifest)
            }
        } else {
            checkForUpdatesManually()
        }
    }

    fun checkForUpdatesManually() {
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Checking
            val prefs = preferencesRepository.preferencesFlow.first()
            val manifestUrl = SecurityUtils.sanitizeHttpsUrl(prefs.updateManifestUrl)
                ?: SecurityUtils.sanitizeHttpsUrl(BuildConfig.OMNIKIT_UPDATE_MANIFEST_URL)

            val result = when {
                manifestUrl != null -> updateManager.checkForUpdate(manifestUrl)
                auth?.currentUser != null && firestore != null -> updateManager.checkForUpdateFromFirestore(firestore)
                else -> {
                    _updateState.value = UpdateUiState.SignInRequired
                    return@launch
                }
            }

            when (result) {
                UpdateCheckResult.UpToDate -> _updateState.value = UpdateUiState.UpToDate
                is UpdateCheckResult.UpdateAvailable -> _updateState.value = UpdateUiState.Available(result.manifest)
                is UpdateCheckResult.Error -> _updateState.value = UpdateUiState.Error(result.message)
            }
        }
    }

    fun startUpdateDownload(manifest: UpdateManifest) {
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _updateState.value = UpdateUiState.Downloading(manifest, 0L, -1L)
            val result = updateManager.downloadAndVerifyApk(manifest) { progress ->
                if (progress is UpdateDownloadProgress.Downloading) {
                    _updateState.value = UpdateUiState.Downloading(
                        manifest,
                        progress.bytesDownloaded,
                        progress.totalBytes
                    )
                }
            }
            when (result) {
                is UpdateDownloadProgress.ReadyToInstall -> {
                    readyApkFile = result.apkFile
                    analyticsTracker.trackEvent("apk_download", dedupBucketKey = "v${manifest.versionCode}")
                    _updateState.value = UpdateUiState.ReadyToInstall(
                        manifest = manifest,
                        apkPath = result.apkFile.absolutePath,
                        needsPermission = result.needsUnknownSourcePermission
                    )
                }
                UpdateDownloadProgress.Cancelled -> {
                    _updateState.value = UpdateUiState.Error("Update download cancelled.")
                }
                is UpdateDownloadProgress.Error -> {
                    _updateState.value = UpdateUiState.Error(result.message)
                }
                is UpdateDownloadProgress.Downloading -> Unit
            }
        }
    }

    fun cancelUpdateDownload() {
        downloadJob?.cancel()
    }

    fun refreshInstallPermission() {
        val current = _updateState.value as? UpdateUiState.ReadyToInstall ?: return
        val needsPerm = !updateManager.canRequestPackageInstalls()
        if (current.needsPermission != needsPerm) {
            _updateState.value = current.copy(needsPermission = needsPerm)
        }
    }

    fun launchInstallerOrPermission() {
        val file = readyApkFile ?: return
        val canInstall = updateManager.canRequestPackageInstalls()
        if (!canInstall) {
            _updateState.value = UpdateUiState.ReadyToInstall(
                manifest = (_updateState.value as? UpdateUiState.ReadyToInstall)?.manifest ?: return,
                apkPath = file.absolutePath,
                needsPermission = true
            )
            return
        }
        updateManager.launchSystemPackageInstaller(file).onFailure { err ->
            _updateState.value = UpdateUiState.Error(
                "Unable to open Android package installer: ${err.localizedMessage}"
            )
        }
    }

    fun openUnknownSourcesSettingsIntent() = updateManager.buildUnknownSourcesSettingsIntent()

    fun dismissUpdateDialog() {
        downloadJob?.cancel()
        _updateState.value = UpdateUiState.Idle
    }
}
