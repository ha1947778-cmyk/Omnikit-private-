package com.example.features.utilities

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.OmnikitToolTopBar
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun CalculatorScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)

    var expression by rememberSaveable { mutableStateOf("") }
    var lastAnswer by rememberSaveable { mutableStateOf("") }

    val evalResult = remember(expression) {
        if (expression.isBlank()) null else CalculatorEngine.evaluate(expression)
    }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            OmnikitToolTopBar(
                title = stringResource(R.string.tool_calculator),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Display Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = MaterialTheme.shapes.large
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        if (lastAnswer.isNotEmpty()) {
                            Text(
                                text = lastAnswer,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                        Text(
                            text = expression.ifEmpty { "0" },
                            style = MaterialTheme.typography.headlineLarge.copy(fontFamily = JetBrainsMonoFontFamily),
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.End,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calc_expression_display")
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        val previewText = when {
                            evalResult == null -> ""
                            evalResult.isSuccess -> "= ${CalculatorEngine.formatNumber(evalResult.getOrThrow())}"
                            else -> evalResult.exceptionOrNull()?.message ?: "Error"
                        }
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = if (evalResult?.isFailure == true) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.testTag("calc_result_display")
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f, fill = false))

                // Standard Arithmetic Keypad
                val rows = listOf(
                    listOf("C" to "C", "(" to "(", ")" to ")", "÷" to "/"),
                    listOf("7" to "7", "8" to "8", "9" to "9", "×" to "*"),
                    listOf("4" to "4", "5" to "5", "6" to "6", "−" to "-"),
                    listOf("1" to "1", "2" to "2", "3" to "3", "+" to "+"),
                    listOf("%" to "%", "0" to "0", "." to ".", "⌫" to "DEL")
                )

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            row.forEach { (label, action) ->
                                val isOperator = action in setOf("/", "*", "-", "+", "%")
                                Button(
                                    onClick = {
                                        when (action) {
                                            "C" -> {
                                                expression = ""
                                                lastAnswer = ""
                                            }
                                            "DEL" -> if (expression.isNotEmpty()) {
                                                expression = expression.dropLast(1)
                                            }
                                            else -> expression += label
                                        }
                                    },
                                    contentPadding = PaddingValues(0.dp),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = when {
                                        action == "C" -> ButtonDefaults.filledTonalButtonColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        isOperator -> ButtonDefaults.filledTonalButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        else -> ButtonDefaults.filledTonalButtonColors()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(58.dp)
                                        .testTag("calc_btn_$label")
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val res = CalculatorEngine.evaluate(expression)
                            res.onSuccess { v ->
                                val formatted = CalculatorEngine.formatNumber(v)
                                lastAnswer = "$expression = $formatted"
                                expression = formatted
                            }
                        },
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .testTag("calc_btn_=")
                    ) {
                        Text(
                            text = "=",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
