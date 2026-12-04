package com.example.features.downloader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.core.utils.FormatUtils
import com.example.features.downloader.providers.DownloadOptionType
import com.example.features.downloader.providers.MediaFormatOption
import com.example.features.downloader.providers.ResolvedMediaResult
import com.example.ui.components.ErrorBanner
import com.example.ui.components.OmnikitToolTopBar

@Composable
fun MediaPreviewScreen(
    viewModel: DownloaderViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    val handleBack = {
        viewModel.cancelActiveJob()
        viewModel.reset()
        onBack()
    }
    BackHandler(onBack = handleBack)

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            OmnikitToolTopBar(
                title = "Media Preview",
                onBack = handleBack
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
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .testTag("media_preview_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (val s = state) {
                    DownloadJobState.Idle -> {
                        item {
                            StatusBannerCard(
                                statusLabel = "Preparing",
                                detail = "Paste a link on Home to begin.",
                                showProgress = false
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = handleBack, modifier = Modifier.fillMaxWidth()) {
                                Text("Back to Home")
                            }
                        }
                    }

                    is DownloadJobState.Preparing -> {
                        item {
                            StatusBannerCard(
                                statusLabel = "Preparing",
                                detail = "Checking link...",
                                showProgress = true
                            )
                            Spacer(Modifier.height(10.dp))
                            CancelButton(onClick = handleBack)
                        }
                    }

                    is DownloadJobState.Resolving -> {
                        item {
                            StatusBannerCard(
                                statusLabel = "Resolving",
                                detail = "Fetching ${s.platform.label} media info and available formats...",
                                showProgress = true
                            )
                            Spacer(Modifier.height(10.dp))
                            CancelButton(onClick = handleBack)
                        }
                    }

                    is DownloadJobState.PreviewReady -> {
                        item {
                            ResolvedMediaHeaderCard(resolved = s.resolved)
                        }
                        item {
                            Text(
                                text = "Select Format",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        items(s.resolved.options, key = { it.id }) { option ->
                            FormatOptionCard(
                                option = option,
                                selected = option.id == s.selectedOptionId,
                                onClick = { viewModel.selectOption(option.id) }
                            )
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { viewModel.startSelectedDownload(context) },
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp)
                                        .testTag("preview_download_button")
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Download ${s.selectedOption.label}")
                                }
                                CancelButton(onClick = handleBack)
                            }
                        }
                    }

                    is DownloadJobState.Downloading -> {
                        item {
                            ResolvedMediaHeaderCard(resolved = s.resolved)
                        }
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Downloading",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = s.option.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (s.totalBytes > 0L) {
                                        val frac = (s.downloadedBytes.toFloat() / s.totalBytes).coerceIn(0f, 1f)
                                        LinearProgressIndicator(
                                            progress = { frac },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            text = "${(frac * 100).toInt()}% · ${FormatUtils.formatFileSize(s.downloadedBytes)} / ${FormatUtils.formatFileSize(s.totalBytes)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        Text(
                                            text = FormatUtils.formatFileSize(s.downloadedBytes),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    CancelButton(onClick = { viewModel.cancelActiveJob() })
                                }
                            }
                        }
                    }

                    is DownloadJobState.Processing -> {
                        item {
                            ResolvedMediaHeaderCard(resolved = s.resolved)
                        }
                        item {
                            StatusBannerCard(
                                statusLabel = "Processing",
                                detail = s.statusLabel,
                                showProgress = true
                            )
                            Spacer(Modifier.height(10.dp))
                            CancelButton(onClick = { viewModel.cancelActiveJob() })
                        }
                    }

                    is DownloadJobState.Completed -> {
                        item {
                            ResolvedMediaHeaderCard(resolved = s.resolved)
                        }
                        item {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("preview_completed_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Completed",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    Text(
                                        text = "${s.fileName} (${FormatUtils.formatFileSize(s.sizeBytes)})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = s.savedLocation,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                FormatUtils.openMedia(context, s.playablePathOrUri, s.mimeType)
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.action_open))
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                FormatUtils.shareMedia(context, s.playablePathOrUri, s.mimeType, s.fileName)
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.action_share))
                                        }
                                    }
                                    TextButton(
                                        onClick = handleBack,
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text("Done")
                                    }
                                }
                            }
                        }
                    }

                    is DownloadJobState.Cancelled -> {
                        if (s.resolved != null) {
                            item { ResolvedMediaHeaderCard(resolved = s.resolved) }
                        }
                        item {
                            ErrorBanner("Cancelled")
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (s.resolved != null) {
                                    Button(
                                        onClick = { viewModel.restorePreviewOptions() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Choose Format")
                                    }
                                }
                                OutlinedButton(
                                    onClick = handleBack,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Back")
                                }
                            }
                        }
                    }

                    is DownloadJobState.Error -> {
                        if (s.resolved != null) {
                            item { ResolvedMediaHeaderCard(resolved = s.resolved) }
                        }
                        item {
                            StatusBannerCard(
                                statusLabel = "Failed",
                                detail = s.message,
                                showProgress = false,
                                isError = true
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (s.resolved != null) {
                                    Button(
                                        onClick = { viewModel.restorePreviewOptions() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Choose Format")
                                    }
                                }
                                OutlinedButton(
                                    onClick = handleBack,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Back")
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
private fun ResolvedMediaHeaderCard(resolved: ResolvedMediaResult) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preview_media_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!resolved.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = resolved.thumbnailUrl,
                    contentDescription = resolved.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .clip(MaterialTheme.shapes.medium)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = resolved.platform.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                if (resolved.durationMs > 0L) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = FormatUtils.formatDurationMs(resolved.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                if (!resolved.authorHandle.isNullOrBlank()) {
                    Text(
                        text = "@${resolved.authorHandle}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Text(
                text = resolved.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FormatOptionCard(
    option: MediaFormatOption,
    selected: Boolean,
    onClick: () -> Unit
) {
    val icon = when (option.type) {
        DownloadOptionType.HD_DOWNLOAD -> Icons.Rounded.HighQuality
        DownloadOptionType.FULL_QUALITY -> Icons.Rounded.Movie
        DownloadOptionType.MP4 -> Icons.Rounded.VideoLibrary
        DownloadOptionType.JUST_MP3 -> Icons.Rounded.Audiotrack
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .testTag("format_option_${option.type.name.lowercase()}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                val meta = buildList {
                    add(option.qualityBadge)
                    if (option.fileSizeBytes > 0L) add(FormatUtils.formatFileSize(option.fileSizeBytes))
                }.joinToString(" · ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = if (selected) "Selected" else "Not selected",
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusBannerCard(
    statusLabel: String,
    detail: String,
    showProgress: Boolean,
    isError: Boolean = false
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = if (isError) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (showProgress) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CancelButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("preview_cancel_button")
    ) {
        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.action_cancel))
    }
}
