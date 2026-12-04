package com.example.features.utilities

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.utils.FormatUtils
import com.example.ui.components.ErrorBanner
import com.example.ui.components.OmnikitToolTopBar
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurrencyExchangeScreen(
    currencyViewModel: CurrencyViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val state by currencyViewModel.state.collectAsStateWithLifecycle()
    var baseCurrency by rememberSaveable { mutableStateOf("USD") }
    var targetCurrency by rememberSaveable { mutableStateOf("PKR") }
    var amountStr by rememberSaveable { mutableStateOf("100") }
    var baseMenu by remember { mutableStateOf(false) }
    var targetMenu by remember { mutableStateOf(false) }

    LaunchedEffect(baseCurrency) {
        currencyViewModel.loadRates(baseCurrency)
    }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            OmnikitToolTopBar(
                title = stringResource(R.string.tool_currency),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { currencyViewModel.loadRates(baseCurrency) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("currency_refresh_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh rates")
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .testTag("currency_exchange_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    OutlinedTextField(
                        value = amountStr,
                        onValueChange = { amountStr = it },
                        label = { Text("Amount ($baseCurrency)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("currency_amount_input")
                    )
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExposedDropdownMenuBox(
                            expanded = baseMenu,
                            onExpandedChange = { baseMenu = !baseMenu },
                            modifier = Modifier.weight(1f)
                        ) {
                            OutlinedTextField(
                                value = baseCurrency,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("From") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = baseMenu) },
                                modifier = Modifier
                                    .menuAnchor()
                                    .fillMaxWidth()
                            )
                            ExposedDropdownMenu(expanded = baseMenu, onDismissRequest = { baseMenu = false }) {
                                currencyViewModel.supportedCurrencies.forEach { code ->
                                    DropdownMenuItem(
                                        text = { Text(code) },
                                        onClick = {
                                            baseCurrency = code
                                            baseMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                val tmp = baseCurrency
                                baseCurrency = targetCurrency
                                targetCurrency = tmp
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("currency_swap_button")
                        ) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = "Swap currencies")
                        }

                        ExposedDropdownMenuBox(
                            expanded = targetMenu,
                            onExpandedChange = { targetMenu = !targetMenu },
                            modifier = Modifier.weight(1f)
                        ) {
                            OutlinedTextField(
                                value = targetCurrency,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("To") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = targetMenu) },
                                modifier = Modifier
                                    .menuAnchor()
                                    .fillMaxWidth()
                            )
                            ExposedDropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                                currencyViewModel.supportedCurrencies.forEach { code ->
                                    DropdownMenuItem(
                                        text = { Text(code) },
                                        onClick = {
                                            targetCurrency = code
                                            targetMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    when (val s = state) {
                        CurrencyUiState.Idle, CurrencyUiState.Loading -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        is CurrencyUiState.Error -> {
                            ErrorBanner(s.message)
                        }
                        is CurrencyUiState.Ready -> {
                            val baseRate = s.rates[baseCurrency] ?: 1.0
                            val targetRate = s.rates[targetCurrency]
                            val amount = amountStr.toDoubleOrNull() ?: 0.0
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (s.warningMessage != null) {
                                    ErrorBanner(s.warningMessage)
                                }
                                if (targetRate == null) {
                                    ErrorBanner("Currency $targetCurrency is unavailable in the current rate table.")
                                } else {
                                    val converted = (amount / baseRate) * targetRate
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        shape = MaterialTheme.shapes.large
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(18.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = "${CalculatorEngine.formatNumber(converted)} $targetCurrency",
                                                style = MaterialTheme.typography.headlineMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("currency_converted_result")
                                            )
                                            Text(
                                                text = "1 $baseCurrency = ${CalculatorEngine.formatNumber(targetRate / baseRate)} $targetCurrency",
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            Text(
                                                text = "Last updated: ${s.rateDate} · ${FormatUtils.formatTimestamp(s.fetchedAtMillis)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
