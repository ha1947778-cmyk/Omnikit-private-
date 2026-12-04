package com.example.owner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Publish
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.core.network.DailyTrendPoint
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.ErrorBanner
import com.example.ui.components.OmnikitToolTopBar
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun OwnerDashboardScreen(
    viewModel: OwnerDashboardViewModel,
    ownerEmail: String,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedDays by viewModel.selectedRangeDays.collectAsStateWithLifecycle()
    val releaseState by viewModel.releaseState.collectAsStateWithLifecycle()

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            OmnikitToolTopBar(
                title = "Owner Analytics Console",
                onBack = onBack,
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh analytics")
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
                    .widthIn(max = 880.dp)
                    .fillMaxSize()
                    .testTag("owner_dashboard_screen"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Verified Owner Session",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = ownerEmail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }

                item {
                    PublishAppUpdateCard(
                        state = releaseState,
                        onPublish = viewModel::publishRelease
                    )
                }

                item {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(7, 30, 90).forEach { days ->
                            FilterChip(
                                selected = selectedDays == days,
                                onClick = { viewModel.selectRange(days) },
                                label = { Text("Last $days Days") }
                            )
                        }
                    }
                }

                when (val state = uiState) {
                    OwnerDashboardUiState.Loading -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }

                    is OwnerDashboardUiState.Error -> {
                        item {
                            ErrorBanner(message = state.message)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { viewModel.refresh() }) {
                                Text("Retry")
                            }
                        }
                    }

                    is OwnerDashboardUiState.Success -> {
                        val data = state.data
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Source: ${data.sourceLabel}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Updated: ${data.lastUpdatedLabel}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MetricCard(
                                    icon = Icons.Rounded.Group,
                                    label = "Active Users (24h)",
                                    value = data.activeUsers24h.toString(),
                                    caption = "Unique pseudonymous install IDs",
                                    modifier = Modifier.weight(1f)
                                )
                                MetricCard(
                                    icon = Icons.AutoMirrored.Rounded.TrendingUp,
                                    label = "Active Users (30d)",
                                    value = data.activeUsers30d.toString(),
                                    caption = "Rolling 30-day active devices",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MetricCard(
                                    icon = Icons.Rounded.InstallMobile,
                                    label = "Total Installations",
                                    value = data.totalInstallations.toString(),
                                    caption = "Unique app installations (not accounts)",
                                    modifier = Modifier.weight(1f)
                                )
                                MetricCard(
                                    icon = Icons.Rounded.SystemUpdateAlt,
                                    label = "APK Downloads",
                                    value = data.totalApkDownloads.toString(),
                                    caption = "Verified release APK downloads",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        item {
                            MetricCard(
                                icon = Icons.Rounded.Download,
                                label = "In-App Media Downloads",
                                value = data.totalMediaDownloads.toString(),
                                caption = "Media downloads completed via Downloader",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = "Daily Active Installations Trend (${state.rangeDays}d)",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (data.dailyTrend.isEmpty()) {
                                        EmptyStateCard(
                                            icon = Icons.AutoMirrored.Rounded.TrendingUp,
                                            message = "No recorded daily telemetry events in this period yet."
                                        )
                                    } else {
                                        DailyTrendBarChart(
                                            points = data.dailyTrend.takeLast(14),
                                            barColor = MaterialTheme.colorScheme.primary,
                                            accentColor = MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                }
                            }
                        }

                        if (data.monthlyTrend.isNotEmpty()) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "Monthly Summary",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        data.monthlyTrend.forEach { month ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(month.month, style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    "${month.activeUsers} active · ${month.apkDownloads} APK",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontFamily = JetBrainsMonoFontFamily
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
}

@Composable
private fun MetricCard(
    icon: ImageVector,
    label: String,
    value: String,
    caption: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DailyTrendBarChart(
    points: List<DailyTrendPoint>,
    barColor: Color,
    accentColor: Color
) {
    val maxVal = (points.maxOfOrNull { maxOf(it.activeUsers, it.apkDownloads) } ?: 1).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
        ) {
            val count = points.size.coerceAtLeast(1)
            val slotWidth = size.width / count
            val barWidth = (slotWidth * 0.52f).coerceIn(8f, 36f)
            val chartHeight = size.height - 16f

            points.forEachIndexed { idx, pt ->
                val ratio = pt.activeUsers.toFloat() / maxVal.toFloat()
                val h = (ratio * chartHeight).coerceAtLeast(4f)
                val x = idx * slotWidth + (slotWidth - barWidth) / 2f
                val y = chartHeight - h
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, h),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                if (pt.apkDownloads > 0) {
                    val apkRatio = pt.apkDownloads.toFloat() / maxVal.toFloat()
                    val apkH = (apkRatio * chartHeight).coerceAtLeast(4f)
                    drawRoundRect(
                        color = accentColor,
                        topLeft = Offset(x + barWidth * 0.25f, chartHeight - apkH),
                        size = Size(barWidth * 0.5f, apkH),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(points.firstOrNull()?.date.orEmpty(), style = MaterialTheme.typography.labelSmall)
            Text("Peak: $maxVal", style = MaterialTheme.typography.labelSmall)
            Text(points.lastOrNull()?.date.orEmpty(), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PublishAppUpdateCard(
    state: ReleasePublisherState,
    onPublish: (
        versionCodeText: String,
        versionName: String,
        apkUrl: String,
        sha256: String,
        mandatory: Boolean,
        releaseNotes: String
    ) -> Unit
) {
    var versionCodeText by rememberSaveable {
        mutableStateOf((BuildConfig.VERSION_CODE + 1).toString())
    }
    var versionName by rememberSaveable { mutableStateOf("1.0.1") }
    var apkUrl by rememberSaveable { mutableStateOf("") }
    var sha256 by rememberSaveable { mutableStateOf("") }
    var releaseNotes by rememberSaveable { mutableStateOf("") }
    var mandatory by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.publishedRelease) {
        val current = state.publishedRelease ?: return@LaunchedEffect
        if (apkUrl.isBlank()) apkUrl = current.apkUrl
        if (versionCodeText == (BuildConfig.VERSION_CODE + 1).toString() && current.versionCode >= BuildConfig.VERSION_CODE) {
            versionCodeText = (current.versionCode + 1).toString()
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("owner_publish_update_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Publish,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Publish In-App Update",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            state.publishedRelease?.let { current ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Live Release: v${current.versionName} (code ${current.versionCode})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Updated: ${current.updatedAtLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = versionCodeText,
                    onValueChange = { versionCodeText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Version Code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = versionName,
                    onValueChange = { versionName = it },
                    label = { Text("Version Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = apkUrl,
                onValueChange = { apkUrl = it },
                label = { Text("Signed APK HTTPS URL") },
                placeholder = { Text("https://.../Omnikit-v1.0.1.apk") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = sha256,
                onValueChange = { sha256 = it },
                label = { Text("APK SHA-256 (64 hex chars)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = releaseNotes,
                onValueChange = { releaseNotes = it },
                label = { Text("Release Notes (1 per line)") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Important / Mandatory Update",
                    style = MaterialTheme.typography.bodyMedium
                )
                Switch(
                    checked = mandatory,
                    onCheckedChange = { mandatory = it }
                )
            }

            state.statusMessage?.let { msg ->
                if (state.isError) {
                    ErrorBanner(message = msg)
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            Button(
                onClick = {
                    onPublish(
                        versionCodeText,
                        versionName,
                        apkUrl,
                        sha256,
                        mandatory,
                        releaseNotes
                    )
                },
                enabled = !state.isPublishing,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("owner_publish_update_button")
            ) {
                Text(if (state.isPublishing) "Publishing..." else "Publish Update to Users")
            }
        }
    }
}

