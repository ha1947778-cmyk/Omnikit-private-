package com.example.owner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface OwnerDashboardUiState {
    data object Loading : OwnerDashboardUiState
    data class Success(val data: OwnerDashboardData, val rangeDays: Int) : OwnerDashboardUiState
    data class Error(val message: String) : OwnerDashboardUiState
}

data class ReleasePublisherState(
    val publishedRelease: PublishedReleaseInfo? = null,
    val isPublishing: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

class OwnerDashboardViewModel(
    private val ownerRepository: OwnerRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<OwnerDashboardUiState>(OwnerDashboardUiState.Loading)
    val uiState: StateFlow<OwnerDashboardUiState> = _uiState.asStateFlow()

    private val _selectedRangeDays = MutableStateFlow(30)
    val selectedRangeDays: StateFlow<Int> = _selectedRangeDays.asStateFlow()

    private val _releaseState = MutableStateFlow(ReleasePublisherState())
    val releaseState: StateFlow<ReleasePublisherState> = _releaseState.asStateFlow()

    init {
        refresh()
    }

    fun selectRange(days: Int) {
        _selectedRangeDays.value = days
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.value = OwnerDashboardUiState.Loading
            val days = _selectedRangeDays.value
            val isOwner = ownerRepository.verifyOwnerAuthorization()
            if (!isOwner) {
                _uiState.value = OwnerDashboardUiState.Error(
                    "Unauthorized: Only the verified owner account may access confidential analytics."
                )
                return@launch
            }
            ownerRepository.fetchLatestPublishedRelease().onSuccess { published ->
                _releaseState.value = _releaseState.value.copy(publishedRelease = published)
            }
            ownerRepository.fetchOwnerAnalytics(days).fold(
                onSuccess = { data ->
                    _uiState.value = OwnerDashboardUiState.Success(data, days)
                },
                onFailure = { err ->
                    _uiState.value = OwnerDashboardUiState.Error(
                        err.localizedMessage ?: "Unable to reach analytics backend."
                    )
                }
            )
        }
    }

    fun publishRelease(
        versionCodeText: String,
        versionName: String,
        apkUrl: String,
        sha256: String,
        mandatory: Boolean,
        releaseNotes: String
    ) {
        val parsedCode = versionCodeText.trim().toLongOrNull()
        if (parsedCode == null) {
            _releaseState.value = _releaseState.value.copy(
                statusMessage = "Enter a valid numeric Version Code.",
                isError = true
            )
            return
        }
        viewModelScope.launch {
            _releaseState.value = _releaseState.value.copy(
                isPublishing = true,
                statusMessage = null,
                isError = false
            )
            ownerRepository.publishAppRelease(
                versionCode = parsedCode,
                versionName = versionName,
                minimumSupportedVersion = 1L,
                apkUrl = apkUrl,
                sha256 = sha256,
                mandatory = mandatory,
                releaseNotes = releaseNotes
            ).fold(
                onSuccess = { published ->
                    _releaseState.value = ReleasePublisherState(
                        publishedRelease = published,
                        isPublishing = false,
                        statusMessage = "Published Omnikit v${published.versionName} (code ${published.versionCode}). Signed-in devices will receive an automatic update notification.",
                        isError = false
                    )
                },
                onFailure = { err ->
                    _releaseState.value = _releaseState.value.copy(
                        isPublishing = false,
                        statusMessage = err.localizedMessage ?: "Failed to publish update.",
                        isError = true
                    )
                }
            )
        }
    }
}
