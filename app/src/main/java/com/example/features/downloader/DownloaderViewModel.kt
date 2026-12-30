package com.example.features.downloader

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.analytics.AnalyticsTracker
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.QueueStatus
import com.example.core.network.NetworkClients
import com.example.core.preferences.UserPreferencesRepository
import com.example.data.repository.OmnikitRepository
import com.example.features.downloader.providers.MediaPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

sealed interface DownloadJobState {
    data object Idle : DownloadJobState
    data class Preparing(val sourceUrl: String) : DownloadJobState
    data class Resolving(
        val sourceUrl: String,
        val platform: MediaPlatform,
        val statusText: String = "Inspecting media link...",
        val elapsedSeconds: Int = 0
    ) : DownloadJobState
    data class PreviewReady(
        val metadata: FetchedMediaMetadata,
        val selectedOptionId: String
    ) : DownloadJobState {
        val selectedOption: MediaQualityOption
            get() = metadata.options.firstOrNull { it.id == selectedOptionId } ?: metadata.options.first()
    }
    data class QueuedInBackground(
        val metadata: FetchedMediaMetadata,
        val option: MediaQualityOption,
        val taskId: String
    ) : DownloadJobState
    data class Cancelled(val metadata: FetchedMediaMetadata?) : DownloadJobState
    data class Error(
        val message: String,
        val metadata: FetchedMediaMetadata? = null,
        val sourceUrl: String = ""
    ) : DownloadJobState
}

class DownloaderViewModel(
    private val repository: OmnikitRepository,
    private val analyticsTracker: AnalyticsTracker? = null,
    private val httpClient: OkHttpClient = NetworkClients.fastExtractorClient,
    private val queueRepository: DownloadQueueRepository? = null,
    private val preferencesRepository: UserPreferencesRepository? = null,
    private val appContext: Context? = null,
    private val remoteExtractorClient: RemoteExtractorClient? = null
) : ViewModel() {

    private val _state = MutableStateFlow<DownloadJobState>(DownloadJobState.Idle)
    val state: StateFlow<DownloadJobState> = _state.asStateFlow()

    val queueItems: StateFlow<List<DownloadQueueEntity>> =
        (queueRepository?.observeQueue() ?: emptyFlow())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private var fetchJob: Job? = null
    private var timerJob: Job? = null
    private var lastMetadata: FetchedMediaMetadata? = null
    private var lastRequestedUrl: String = ""
    private var lastResolveClickMs: Long = 0L
    private var lastEnqueueClickMs: Long = 0L

    private fun resolveClient(): RemoteExtractorClient? {
        if (remoteExtractorClient != null) return remoteExtractorClient
        val ctx = appContext ?: return null
        val prefs = preferencesRepository ?: return null
        val cfgRepo = ServerConfigRepository(ctx, httpClient, prefs)
        return RemoteExtractorClient(httpClient, cfgRepo)
    }

    fun resolveForPreview(rawUrl: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastResolveClickMs < 400L) return false

        val validation = MediaDownloaderEngine.validateAndClassifyUrl(rawUrl)
        if (!validation.isValid) {
            _state.value = DownloadJobState.Error(
                message = validation.errorMessage ?: "Invalid link URL.",
                sourceUrl = rawUrl.trim()
            )
            return false
        }
        lastResolveClickMs = now
        lastRequestedUrl = validation.normalizedUrl

        fetchJob?.cancel()
        timerJob?.cancel()
        lastMetadata = null

        _state.value = DownloadJobState.Resolving(
            sourceUrl = validation.normalizedUrl,
            platform = validation.platform,
            statusText = if (RemoteExtractorClient.isKnownSocialVideoHost(RemoteExtractorClient.extractHost(validation.normalizedUrl)) &&
                !RemoteExtractorClient.hasDirectFileExtension(validation.normalizedUrl)
            ) {
                "Fetching formats..."
            } else {
                "Checking direct link..."
            },
            elapsedSeconds = 0
        )

        timerJob = viewModelScope.launch {
            var elapsed = 0
            while (isActive) {
                delay(1_000L)
                elapsed++
                val current = _state.value
                if (current is DownloadJobState.Resolving) {
                    _state.value = current.copy(elapsedSeconds = elapsed)
                } else {
                    break
                }
            }
        }

        fetchJob = viewModelScope.launch {
            val client = resolveClient()
            val result: Result<FetchedMediaMetadata> = try {
                if (client == null) {
                    Result.failure(IllegalStateException("Extractor client is unavailable."))
                } else {
                    client.fetchMediaInfo(validation.normalizedUrl) { status ->
                        val current = _state.value
                        if (current is DownloadJobState.Resolving) {
                            _state.value = current.copy(statusText = status)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                timerJob?.cancel()
            }

            result.fold(
                onSuccess = { metadata ->
                    lastMetadata = metadata
                    _state.value = DownloadJobState.PreviewReady(
                        metadata = metadata,
                        selectedOptionId = metadata.options.first().id
                    )
                },
                onFailure = { err ->
                    _state.value = DownloadJobState.Error(
                        message = err.localizedMessage ?: "Unable to fetch media formats from this link.",
                        sourceUrl = validation.normalizedUrl
                    )
                }
            )
        }
        return true
    }

    fun retryLastFetch() {
        val url = lastRequestedUrl.ifBlank {
            (_state.value as? DownloadJobState.Error)?.sourceUrl.orEmpty()
        }
        if (url.isNotBlank()) {
            lastResolveClickMs = 0L
            resolveForPreview(url)
        }
    }

    fun selectOption(optionId: String) {
        val current = _state.value as? DownloadJobState.PreviewReady ?: return
        if (current.metadata.options.any { it.id == optionId }) {
            _state.value = current.copy(selectedOptionId = optionId)
        }
    }

    fun enqueueSelectedDownload(context: Context, onEnqueued: (String) -> Unit = {}) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastEnqueueClickMs < 500L) return

        val current = _state.value
        val metadata = when (current) {
            is DownloadJobState.PreviewReady -> current.metadata
            is DownloadJobState.Cancelled -> current.metadata
            is DownloadJobState.Error -> current.metadata
            else -> lastMetadata
        } ?: return

        val option = when (current) {
            is DownloadJobState.PreviewReady -> current.selectedOption
            else -> metadata.options.firstOrNull()
        } ?: return

        val repo = queueRepository ?: return
        lastEnqueueClickMs = now

        viewModelScope.launch {
            val task = repo.enqueue(metadata, option)
            analyticsTracker?.trackEvent(
                eventType = "media_download",
                dedupBucketKey = "${metadata.platform.name}_${option.id}"
            )
            DownloadForegroundService.startOrEnqueue(context.applicationContext, task.taskId)
            _state.value = DownloadJobState.QueuedInBackground(
                metadata = metadata,
                option = option,
                taskId = task.taskId
            )
            onEnqueued(task.taskId)
        }
    }

    fun resumePausedByUpdateIfNeeded(context: Context, autoResume: Boolean = true) {
        val repo = queueRepository ?: return
        viewModelScope.launch {
            val paused = repo.getPausedByUpdateTasks()
            if (paused.isNotEmpty() && autoResume) {
                DownloadForegroundService.sendAction(
                    context.applicationContext,
                    DownloadForegroundService.ACTION_RESUME_AFTER_UPDATE
                )
            }
        }
    }

    fun resumeAllPausedByUpdate(context: Context) {
        DownloadForegroundService.sendAction(
            context.applicationContext,
            DownloadForegroundService.ACTION_RESUME_AFTER_UPDATE
        )
    }

    fun pauseTask(context: Context, taskId: String) {
        DownloadForegroundService.sendAction(
            context.applicationContext,
            DownloadForegroundService.ACTION_PAUSE,
            taskId
        )
    }

    fun resumeTask(context: Context, taskId: String) {
        DownloadForegroundService.sendAction(
            context.applicationContext,
            DownloadForegroundService.ACTION_RESUME,
            taskId
        )
    }

    fun cancelTask(context: Context, taskId: String) {
        DownloadForegroundService.sendAction(
            context.applicationContext,
            DownloadForegroundService.ACTION_CANCEL,
            taskId
        )
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch {
            queueRepository?.deleteTask(taskId)
        }
    }

    fun clearFinishedTasks() {
        viewModelScope.launch {
            queueRepository?.clearFinished()
        }
    }

    fun verifySavedFilesExist() {
        viewModelScope.launch {
            queueRepository?.verifySavedFilesExist()
        }
    }

    fun markBatteryPromptShown() {
        viewModelScope.launch {
            preferencesRepository?.setBatteryPromptShown(true)
        }
    }

    fun restorePreviewOptions() {
        val meta = lastMetadata ?: return
        _state.value = DownloadJobState.PreviewReady(
            metadata = meta,
            selectedOptionId = meta.options.first().id
        )
    }

    fun cancelPreviewFetch() {
        fetchJob?.cancel()
        timerJob?.cancel()
        _state.value = DownloadJobState.Cancelled(lastMetadata)
    }

    fun clearPreviewIfIdle() {
        fetchJob?.cancel()
        timerJob?.cancel()
        lastMetadata = null
        _state.value = DownloadJobState.Idle
    }
}
