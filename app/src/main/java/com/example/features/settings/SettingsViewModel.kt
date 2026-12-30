package com.example.features.settings

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.analytics.AnalyticsTracker
import com.example.core.database.QueueStatus
import com.example.core.preferences.UserPreferencesRepository
import com.example.core.security.SecurityUtils
import com.example.features.downloader.DownloadForegroundService
import com.example.features.downloader.DownloadQueueRepository
import com.example.features.downloader.ServerConfigRepository
import com.example.updater.ApkUpdateManager
import com.example.updater.ManifestValidator
import com.example.updater.UpdateCheckResult
import com.example.updater.UpdateDownloadProgress
import com.example.updater.UpdateManifest
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val manifest: UpdateManifest) : UpdateUiState
    data class Downloading(val manifest: UpdateManifest, val bytesDownloaded: Long, val totalBytes: Long) : UpdateUiState
    data class ReadyToInstall(val manifest: UpdateManifest, val apkPath: String, val needsPermission: Boolean) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

sealed interface ExtractorServerUiState {
    data object Idle : ExtractorServerUiState
    data object Testing : ExtractorServerUiState
    data class Success(val message: String) : ExtractorServerUiState
    data class Error(val message: String) : ExtractorServerUiState
}

class SettingsViewModel(
    private val updateManager: ApkUpdateManager,
    private val preferencesRepository: UserPreferencesRepository,
    private val analyticsTracker: AnalyticsTracker,
    private val queueRepository: DownloadQueueRepository? = null,
    private val serverConfigRepository: ServerConfigRepository? = null
) : ViewModel() {

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _serverState = MutableStateFlow<ExtractorServerUiState>(ExtractorServerUiState.Idle)
    val serverState: StateFlow<ExtractorServerUiState> = _serverState.asStateFlow()

    private var downloadJob: Job? = null
    private var queueObserveJob: Job? = null
    private var activeUpdateTaskId: String? = null
    private var readyApkFile: File? = null

    fun saveCustomServerUrl(rawUrl: String) {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            viewModelScope.launch {
                preferencesRepository.setCustomExtractorServerUrl("")
                _serverState.value = ExtractorServerUiState.Success("Custom server cleared. Using default config endpoints.")
            }
            return
        }
        val safeUrl = SecurityUtils.sanitizeHttpsUrl(trimmed)
        if (safeUrl == null) {
            _serverState.value = ExtractorServerUiState.Error("Server URL must start with https://")
            return
        }
        viewModelScope.launch {
            preferencesRepository.setCustomExtractorServerUrl(safeUrl)
            _serverState.value = ExtractorServerUiState.Success("Saved custom server URL.")
        }
    }

    fun pingExtractorServer(rawUrl: String) {
        val repo = serverConfigRepository ?: run {
            _serverState.value = ExtractorServerUiState.Error("Server config unavailable.")
            return
        }
        viewModelScope.launch {
            _serverState.value = ExtractorServerUiState.Testing
            val target = rawUrl.trim().ifBlank {
                repo.getOrderedEndpoints().firstOrNull()?.url.orEmpty()
            }
            if (target.isBlank()) {
                _serverState.value = ExtractorServerUiState.Error("Enter your Cloudflare Worker or server HTTPS URL first.")
                return@launch
            }
            repo.pingEndpoint(target).fold(
                onSuccess = { latencyMs ->
                    _serverState.value = ExtractorServerUiState.Success("Online · ${latencyMs} ms response")
                },
                onFailure = { err ->
                    _serverState.value = ExtractorServerUiState.Error(err.message ?: "Server unreachable.")
                }
            )
        }
    }

    fun refreshServerConfig() {
        val repo = serverConfigRepository ?: return
        viewModelScope.launch {
            _serverState.value = ExtractorServerUiState.Testing
            repo.refreshRemoteConfig().fold(
                onSuccess = { cfg ->
                    _serverState.value = ExtractorServerUiState.Success(
                        "Config synced (${cfg.endpoints.size} endpoint${if (cfg.endpoints.size == 1) "" else "s"})."
                    )
                },
                onFailure = { err ->
                    _serverState.value = ExtractorServerUiState.Error(
                        err.message ?: "Could not refresh server_config.json."
                    )
                }
            )
        }
    }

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

            val result = if (manifestUrl != null) {
                updateManager.checkForUpdate(manifestUrl)
            } else {
                UpdateCheckResult.Error("No update source URL is configured for this build.")
            }

            when (result) {
                UpdateCheckResult.UpToDate -> _updateState.value = UpdateUiState.UpToDate
                is UpdateCheckResult.UpdateAvailable -> _updateState.value = UpdateUiState.Available(result.manifest)
                is UpdateCheckResult.Error -> _updateState.value = UpdateUiState.Error(result.message)
            }
        }
    }

    /**
     * Starts APK update download inside DownloadForegroundService so it survives app minimize,
     * swipe-away, or screen lock with exact byte-level resume. Falls back to coroutine download
     * only if queueRepository is absent (e.g., standalone unit test).
     */
    fun startUpdateDownload(manifest: UpdateManifest, context: Context? = null) {
        val repo = queueRepository
        if (repo != null && context != null) {
            val selectedAsset = ManifestValidator.selectBestAsset(manifest, Build.SUPPORTED_ABIS)
            viewModelScope.launch {
                val task = repo.enqueueAppUpdate(manifest, selectedAsset)
                activeUpdateTaskId = task.taskId
                _updateState.value = UpdateUiState.Downloading(manifest, task.downloadedBytes, task.totalBytes)
                DownloadForegroundService.startOrEnqueue(context.applicationContext, task.taskId)

                queueObserveJob?.cancel()
                queueObserveJob = viewModelScope.launch {
                    repo.observeQueue().collect { items ->
                        val live = items.firstOrNull { it.taskId == task.taskId } ?: return@collect
                        when (live.status) {
                            QueueStatus.QUEUED, QueueStatus.PREPARING, QueueStatus.DOWNLOADING -> {
                                _updateState.value = UpdateUiState.Downloading(
                                    manifest = manifest,
                                    bytesDownloaded = live.downloadedBytes,
                                    totalBytes = live.totalBytes
                                )
                            }
                            QueueStatus.COMPLETED -> {
                                val file = File(live.savedUri)
                                readyApkFile = file
                                analyticsTracker.trackEvent("apk_download", dedupBucketKey = "v${manifest.versionCode}")
                                _updateState.value = UpdateUiState.ReadyToInstall(
                                    manifest = manifest,
                                    apkPath = file.absolutePath,
                                    needsPermission = !updateManager.canRequestPackageInstalls()
                                )
                                queueObserveJob?.cancel()
                            }
                            QueueStatus.FAILED -> {
                                _updateState.value = UpdateUiState.Error(live.errorMessage ?: "APK update download failed.")
                                queueObserveJob?.cancel()
                            }
                            QueueStatus.CANCELLED -> {
                                _updateState.value = UpdateUiState.Error("Update download cancelled.")
                                queueObserveJob?.cancel()
                            }
                            else -> Unit
                        }
                    }
                }
            }
            return
        }

        // Direct fallback for tests without foreground service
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

    fun cancelUpdateDownload(context: Context? = null) {
        downloadJob?.cancel()
        val taskId = activeUpdateTaskId
        if (!taskId.isNullOrBlank() && context != null) {
            DownloadForegroundService.sendAction(
                context.applicationContext,
                DownloadForegroundService.ACTION_CANCEL,
                taskId
            )
        }
        queueObserveJob?.cancel()
    }

    fun refreshInstallPermission() {
        val current = _updateState.value as? UpdateUiState.ReadyToInstall ?: return
        val needsPerm = !updateManager.canRequestPackageInstalls()
        if (current.needsPermission != needsPerm) {
            _updateState.value = current.copy(needsPermission = needsPerm)
        }
    }

    /**
     * Right BEFORE launching the Android package installer:
     * automatically pauses all active media downloads, flushes exact byte offsets + ETags
     * to Room DB, and marks them PAUSED_BY_UPDATE so they auto-resume after the update completes.
     */
    fun launchInstallerOrPermission(context: Context? = null) {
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

        viewModelScope.launch {
            val repo = queueRepository
            if (repo != null) {
                if (context != null) {
                    DownloadForegroundService.sendAction(
                        context.applicationContext,
                        DownloadForegroundService.ACTION_PAUSE_ALL_FOR_UPDATE,
                        activeUpdateTaskId.orEmpty()
                    )
                }
                repo.pauseAllMediaForUpdate(excludeTaskId = activeUpdateTaskId.orEmpty())
            }
            updateManager.launchSystemPackageInstaller(file).onFailure { err ->
                _updateState.value = UpdateUiState.Error(
                    "Unable to open Android package installer: ${err.localizedMessage}"
                )
            }
        }
    }

    fun openUnknownSourcesSettingsIntent() = updateManager.buildUnknownSourcesSettingsIntent()

    fun dismissUpdateDialog() {
        downloadJob?.cancel()
        queueObserveJob?.cancel()
        _updateState.value = UpdateUiState.Idle
    }
}
