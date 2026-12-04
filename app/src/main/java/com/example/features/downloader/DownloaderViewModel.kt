package com.example.features.downloader

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.analytics.AnalyticsTracker
import com.example.core.database.DownloadRecordEntity
import com.example.core.network.NetworkClients
import com.example.data.repository.OmnikitRepository
import com.example.features.downloader.providers.MediaFormatOption
import com.example.features.downloader.providers.MediaPlatform
import com.example.features.downloader.providers.ResolvedMediaResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

sealed interface DownloadJobState {
    data object Idle : DownloadJobState
    data class Preparing(val sourceUrl: String) : DownloadJobState
    data class Resolving(val sourceUrl: String, val platform: MediaPlatform) : DownloadJobState
    data class PreviewReady(
        val resolved: ResolvedMediaResult,
        val selectedOptionId: String
    ) : DownloadJobState {
        val selectedOption: MediaFormatOption
            get() = resolved.options.firstOrNull { it.id == selectedOptionId } ?: resolved.options.first()
    }
    data class Downloading(
        val resolved: ResolvedMediaResult,
        val option: MediaFormatOption,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : DownloadJobState
    data class Processing(
        val resolved: ResolvedMediaResult,
        val option: MediaFormatOption,
        val statusLabel: String
    ) : DownloadJobState
    data class Completed(
        val resolved: ResolvedMediaResult,
        val option: MediaFormatOption,
        val fileName: String,
        val savedLocation: String,
        val playablePathOrUri: String,
        val mimeType: String,
        val sizeBytes: Long
    ) : DownloadJobState
    data class Cancelled(val resolved: ResolvedMediaResult?) : DownloadJobState
    data class Error(
        val message: String,
        val resolved: ResolvedMediaResult? = null
    ) : DownloadJobState
}

class DownloaderViewModel(
    private val repository: OmnikitRepository,
    private val analyticsTracker: AnalyticsTracker? = null,
    private val httpClient: OkHttpClient = NetworkClients.okHttpClient
) : ViewModel() {

    private val _state = MutableStateFlow<DownloadJobState>(DownloadJobState.Idle)
    val state: StateFlow<DownloadJobState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var lastResolved: ResolvedMediaResult? = null

    fun resolveForPreview(rawUrl: String): Boolean {
        val validation = MediaDownloaderEngine.validateAndClassifyUrl(rawUrl)
        if (!validation.isValid) {
            _state.value = DownloadJobState.Error(validation.errorMessage ?: "Invalid link URL.")
            return false
        }

        activeJob?.cancel()
        lastResolved = null
        activeJob = viewModelScope.launch {
            _state.value = DownloadJobState.Preparing(validation.normalizedUrl)
            _state.value = DownloadJobState.Resolving(validation.normalizedUrl, validation.platform)
            MediaDownloaderEngine.resolveMedia(httpClient, validation).fold(
                onSuccess = { resolved ->
                    lastResolved = resolved
                    _state.value = DownloadJobState.PreviewReady(
                        resolved = resolved,
                        selectedOptionId = resolved.options.first().id
                    )
                },
                onFailure = { err ->
                    _state.value = DownloadJobState.Error(
                        message = err.localizedMessage ?: "Unable to resolve media from this link."
                    )
                }
            )
        }
        return true
    }

    fun selectOption(optionId: String) {
        val current = _state.value as? DownloadJobState.PreviewReady ?: return
        if (current.resolved.options.any { it.id == optionId }) {
            _state.value = current.copy(selectedOptionId = optionId)
        }
    }

    fun startSelectedDownload(context: Context) {
        val resolved = when (val current = _state.value) {
            is DownloadJobState.PreviewReady -> current.resolved
            is DownloadJobState.Cancelled -> current.resolved
            is DownloadJobState.Error -> current.resolved
            else -> lastResolved
        } ?: return

        val option = when (val current = _state.value) {
            is DownloadJobState.PreviewReady -> current.selectedOption
            else -> resolved.options.firstOrNull()
        } ?: return

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _state.value = DownloadJobState.Downloading(
                resolved = resolved,
                option = option,
                downloadedBytes = 0L,
                totalBytes = option.fileSizeBytes
            )

            try {
                val res = MediaDownloaderEngine.downloadOption(
                    client = httpClient,
                    context = context.applicationContext,
                    resolved = resolved,
                    option = option,
                    onProgress = { downloaded, total ->
                        _state.value = DownloadJobState.Downloading(resolved, option, downloaded, total)
                    },
                    onProcessing = { statusLabel ->
                        _state.value = DownloadJobState.Processing(resolved, option, statusLabel)
                    }
                )

                res.fold(
                    onSuccess = { saved ->
                        repository.recordDownload(
                            DownloadRecordEntity(
                                url = resolved.sourceUrl,
                                title = resolved.title,
                                platform = resolved.platform.label,
                                fileName = saved.fileName,
                                localUri = saved.playablePathOrUri,
                                mimeType = saved.mimeType,
                                sizeBytes = saved.sizeBytes,
                                status = "COMPLETED"
                            )
                        )
                        analyticsTracker?.trackEvent(
                            eventType = "media_download",
                            dedupBucketKey = "${resolved.platform.name}_${option.type.name}"
                        )
                        DownloadNotificationHelper.showDownloadCompleteNotification(
                            context = context.applicationContext,
                            fileName = saved.fileName,
                            playablePathOrUri = saved.playablePathOrUri,
                            mimeType = saved.mimeType
                        )
                        _state.value = DownloadJobState.Completed(
                            resolved = resolved,
                            option = option,
                            fileName = saved.fileName,
                            savedLocation = saved.displayLocation,
                            playablePathOrUri = saved.playablePathOrUri,
                            mimeType = saved.mimeType,
                            sizeBytes = saved.sizeBytes
                        )
                    },
                    onFailure = { err ->
                        repository.recordDownload(
                            DownloadRecordEntity(
                                url = resolved.sourceUrl,
                                title = resolved.title,
                                platform = resolved.platform.label,
                                fileName = option.label,
                                status = "FAILED",
                                errorMessage = err.localizedMessage
                            )
                        )
                        _state.value = DownloadJobState.Error(
                            message = err.localizedMessage ?: "Download failed.",
                            resolved = resolved
                        )
                    }
                )
            } catch (e: CancellationException) {
                repository.recordDownload(
                    DownloadRecordEntity(
                        url = resolved.sourceUrl,
                        title = resolved.title,
                        platform = resolved.platform.label,
                        fileName = option.label,
                        status = "CANCELLED"
                    )
                )
                _state.value = DownloadJobState.Cancelled(resolved)
                throw e
            }
        }
    }

    fun restorePreviewOptions() {
        val resolved = lastResolved ?: return
        _state.value = DownloadJobState.PreviewReady(
            resolved = resolved,
            selectedOptionId = resolved.options.first().id
        )
    }

    fun cancelActiveJob() {
        activeJob?.cancel()
        _state.value = DownloadJobState.Cancelled(lastResolved)
    }

    fun reset() {
        activeJob?.cancel()
        lastResolved = null
        _state.value = DownloadJobState.Idle
    }
}
