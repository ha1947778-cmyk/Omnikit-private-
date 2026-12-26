package com.example.features.downloader

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.analytics.AnalyticsTracker
import com.example.core.database.DownloadQueueEntity
import com.example.core.network.NetworkClients
import com.example.core.preferences.UserPreferencesRepository
import com.example.data.repository.OmnikitRepository
import com.example.features.downloader.providers.DirectMediaProvider
import com.example.features.downloader.providers.InMemorySessionCookieJar
import com.example.features.downloader.providers.MediaPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

sealed interface DownloadJobState {
    data object Idle : DownloadJobState
    data class Preparing(val sourceUrl: String) : DownloadJobState
    data class Resolving(val sourceUrl: String, val platform: MediaPlatform) : DownloadJobState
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
        val metadata: FetchedMediaMetadata? = null
    ) : DownloadJobState
}

class DownloaderViewModel(
    private val repository: OmnikitRepository,
    private val analyticsTracker: AnalyticsTracker? = null,
    private val httpClient: OkHttpClient = NetworkClients.okHttpClient,
    private val queueRepository: DownloadQueueRepository? = null,
    private val preferencesRepository: UserPreferencesRepository? = null,
    private val appContext: Context? = null
) : ViewModel() {

    private val _state = MutableStateFlow<DownloadJobState>(DownloadJobState.Idle)
    val state: StateFlow<DownloadJobState> = _state.asStateFlow()

    val queueItems: StateFlow<List<DownloadQueueEntity>> =
        (queueRepository?.observeQueue() ?: emptyFlow())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private var fetchJob: Job? = null
    private var lastMetadata: FetchedMediaMetadata? = null
    private var lastResolveClickMs: Long = 0L
    private var lastEnqueueClickMs: Long = 0L

    fun resolveForPreview(rawUrl: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastResolveClickMs < 450L) return false

        val validation = MediaDownloaderEngine.validateAndClassifyUrl(rawUrl)
        if (!validation.isValid) {
            _state.value = DownloadJobState.Error(validation.errorMessage ?: "Invalid link URL.")
            return false
        }
        lastResolveClickMs = now

        fetchJob?.cancel()
        lastMetadata = null
        fetchJob = viewModelScope.launch {
            _state.value = DownloadJobState.Resolving(validation.normalizedUrl, validation.platform)

            val ctx = appContext
            val result: Result<FetchedMediaMetadata> = try {
                // Fast HEAD check for direct binary files (MP4/MP3/PDF/etc.)
                val directProbe = if (validation.platform == MediaPlatform.DIRECT) {
                    probeDirectBinary(validation.normalizedUrl)
                } else null

                if (directProbe != null) {
                    Result.success(directProbe)
                } else if (ctx != null) {
                    YtDlpEngine.fetchMediaInfo(ctx, validation.normalizedUrl, validation.platform)
                } else {
                    Result.failure(IllegalStateException("Download engine context unavailable."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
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
                        message = err.localizedMessage ?: "Unable to fetch media info from this link."
                    )
                }
            )
        }
        return true
    }

    private suspend fun probeDirectBinary(url: String): FetchedMediaMetadata? {
        val lowerPath = url.substringBefore('?').lowercase()
        val looksDirect = listOf(".mp4", ".mkv", ".webm", ".mov", ".mp3", ".m4a", ".opus", ".wav", ".pdf", ".zip")
            .any { lowerPath.endsWith(it) }
        if (!looksDirect) return null

        val cookieJar = InMemorySessionCookieJar()
        val sessionClient = httpClient.newBuilder().cookieJar(cookieJar).build()
        val res = DirectMediaProvider.resolve(sessionClient, cookieJar, url).getOrNull() ?: return null
        val options = res.options.map { opt ->
            MediaQualityOption(
                id = opt.id,
                label = if (opt.isAudioOnly) "Audio (${opt.extension.uppercase()})" else "Original File (${opt.extension.uppercase()})",
                subLabel = "Direct resumable download",
                qualityBadge = opt.qualityBadge,
                formatSelector = "direct",
                outputContainer = opt.extension,
                mimeType = opt.mimeType,
                approxSizeBytes = opt.fileSizeBytes,
                isAudioOnly = opt.isAudioOnly,
                isDirectFile = true,
                directUrl = opt.candidateUrls.firstOrNull() ?: url
            )
        }
        return FetchedMediaMetadata(
            sourceUrl = res.sourceUrl,
            platform = MediaPlatform.DIRECT,
            title = res.title,
            authorHandle = null,
            thumbnailUrl = res.thumbnailUrl,
            durationMs = res.durationMs.coerceAtLeast(0L),
            maxHeight = 0,
            options = options,
            isDirectFile = true
        )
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
        _state.value = DownloadJobState.Cancelled(lastMetadata)
    }

    fun clearPreviewIfIdle() {
        // Does NOT cancel any background DownloadForegroundService tasks
        fetchJob?.cancel()
        lastMetadata = null
        _state.value = DownloadJobState.Idle
    }
}
