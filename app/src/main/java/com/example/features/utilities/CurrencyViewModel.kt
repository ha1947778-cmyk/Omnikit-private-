package com.example.features.utilities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.network.CurrencyApiService
import com.example.core.network.FrankfurterResponse
import com.example.core.network.NetworkClients
import com.example.core.preferences.UserPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface CurrencyUiState {
    data object Idle : CurrencyUiState
    data object Loading : CurrencyUiState
    data class Ready(
        val base: String,
        val rateDate: String,
        val fetchedAtMillis: Long,
        val rates: Map<String, Double>,
        val isFromCache: Boolean,
        val warningMessage: String? = null
    ) : CurrencyUiState
    data class Error(val message: String) : CurrencyUiState
}

class CurrencyViewModel(
    private val currencyApi: CurrencyApiService,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _state = MutableStateFlow<CurrencyUiState>(CurrencyUiState.Idle)
    val state: StateFlow<CurrencyUiState> = _state.asStateFlow()

    val supportedCurrencies = listOf(
        "USD", "EUR", "GBP", "PKR", "AED", "SAR", "INR", "CAD", "AUD", "JPY", "CNY", "CHF", "TRY"
    )

    fun loadRates(baseCurrency: String) {
        viewModelScope.launch {
            _state.value = CurrencyUiState.Loading
            try {
                val response = currencyApi.getLatestRates(baseCurrency)
                val fullRates = response.rates.toMutableMap().apply { put(response.base, 1.0) }
                val now = System.currentTimeMillis()
                val json = NetworkClients.moshi.adapter(FrankfurterResponse::class.java).toJson(
                    response.copy(rates = fullRates)
                )
                preferencesRepository.saveCachedCurrencyRates(json, response.date, now)
                _state.value = CurrencyUiState.Ready(
                    base = response.base,
                    rateDate = response.date,
                    fetchedAtMillis = now,
                    rates = fullRates,
                    isFromCache = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val prefs = preferencesRepository.preferencesFlow.first()
                if (prefs.cachedRatesJson.isNotBlank()) {
                    val cached = runCatching {
                        NetworkClients.moshi.adapter(FrankfurterResponse::class.java)
                            .fromJson(prefs.cachedRatesJson)
                    }.getOrNull()
                    if (cached != null && cached.rates.isNotEmpty()) {
                        _state.value = CurrencyUiState.Ready(
                            base = cached.base,
                            rateDate = cached.date,
                            fetchedAtMillis = prefs.cachedRatesFetchedAt,
                            rates = cached.rates,
                            isFromCache = true,
                            warningMessage = "Offline — Showing cached rate (stale, updated ${cached.date})."
                        )
                        return@launch
                    }
                }
                _state.value = CurrencyUiState.Error(
                    "Unable to fetch live ECB exchange rates: ${e.localizedMessage ?: "No internet connection"}"
                )
            }
        }
    }
}
