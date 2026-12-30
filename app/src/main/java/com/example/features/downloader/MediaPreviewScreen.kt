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
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.QueueStatus
import com.example.core.utils.FormatUtils
import com.example.ui.components.ErrorBanner
import com.example.ui.components.OmnikitToolTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaPreviewScreen(
    viewModel: DownloaderViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val queueItems by viewModel.queueItems.collectAsStateWithLifecycle()
    var showQualitySheet by remember { mutableStateOf(false) }

    // Navigating back never cancels active background downloads
    val handleBack = {
        val current = state
        if (current is DownloadJobState.Resolving || current is DownloadJobState.Preparing) {
            viewModel.cancelPreviewFetch()
        }
        viewModel.clearPreviewIfIdle()
        onBack()
    }
    BackHandler(onBack = handleBack)

    val previewState = state as? DownloadJobState.PreviewReady
    if (showQualitySheet && previewState != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            QualitySelectorSheetContent(
                metadata = previewState.metadata,
                selectedOptionId = previewState.selectedOptionId,
                onSelect = { viewModel.selectOption(it) },
                onConfirmDownload = {
                    showQualitySheet = false
                    viewModel.enqueueSelectedDownload(context)
                }
            )
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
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
                            OutlinedButton(
                                onClick = handleBack,
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text("Back to Home")
                            }
                        }
                    }

                    is DownloadJobState.Preparing -> {
                        item {
                            StatusBannerCard(
                                statusLabel = "Preparing",
                                detail = "Starting fast format check...",
                                showProgress = true
                            )
                            Spacer(Modifier.height(10.dp))
                            CancelFetchButton(onClick = handleBack)
                        }
                    }

                    is DownloadJobState.Resolving -> {
                        item {
                            val timerLabel = if (s.elapsedSeconds > 0) " (${s.elapsedSeconds}s)" else ""
                            StatusBannerCard(
                                statusLabel = "Fetching Formats$timerLabel",
                                detail = s.statusText,
                                showProgress = true,
                                extraNote = if (s.elapsedSeconds >= 5) {
                                    "Still waiting on remote server (auto-timeout at 12s)..."
                                } else null
                            )
                            Spacer(Modifier.height(10.dp))
                            CancelFetchButton(onClick = handleBack)
                        }
                    }

                    is DownloadJobState.PreviewReady -> {
                        item {
                            MetadataHeaderCard(metadata = s.metadata)
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Available Qualities",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                TextButton(
                                    onClick = { showQualitySheet = true },
                                    modifier = Modifier.testTag("open_quality_sheet_button")
                                ) {
                                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("All Formats")
                                }
                            }
                        }

                        val videoOpts = s.metadata.options.filter { !it.isAudioOnly }
                        val audioOpts = s.metadata.options.filter { it.isAudioOnly }
                        if (videoOpts.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Video",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            items(videoOpts, key = { it.id }) { option ->
                                QualityOptionRow(
                                    option = option,
                                    selected = option.id == s.selectedOptionId,
                                    onClick = { viewModel.selectOption(option.id) }
                                )
                            }
                        }
                        if (audioOpts.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Audio",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            items(audioOpts, key = { it.id }) { option ->
                                QualityOptionRow(
                                    option = option,
                                    selected = option.id == s.selectedOptionId,
                                    onClick = { viewModel.selectOption(option.id) }
                                )
                            }
                        }

                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { viewModel.enqueueSelectedDownload(context) },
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
                                CancelFetchButton(onClick = handleBack)
                            }
                        }
                    }

                    is DownloadJobState.QueuedInBackground -> {
                        val liveTask = queueItems.firstOrNull { it.taskId == s.taskId }
                        item {
                            MetadataHeaderCard(metadata = s.metadata)
                        }
                        item {
                            BackgroundTaskStatusCard(
                                task = liveTask,
                                fallbackLabel = s.option.label,
                                onPause = { viewModel.pauseTask(context, s.taskId) },
                                onResume = { viewModel.resumeTask(context, s.taskId) },
                                onCancel = { viewModel.cancelTask(context, s.taskId) },
                                onOpen = { uri, mime -> FormatUtils.openMedia(context, uri, mime) },
                                onShare = { uri, mime, name -> FormatUtils.shareMedia(context, uri, mime, name) },
                                onDone = handleBack
                            )
                        }
                        item {
                            OutlinedButton(
                                onClick = { viewModel.restorePreviewOptions() },
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text("Download Another Quality")
                            }
                        }
                    }

                    is DownloadJobState.Cancelled -> {
                        if (s.metadata != null) {
                            item { MetadataHeaderCard(metadata = s.metadata) }
                        }
                        item {
                            ErrorBanner("Cancelled")
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (s.metadata != null) {
                                    Button(
                                        onClick = { viewModel.restorePreviewOptions() },
                                        modifier = Modifier.weight(1f).height(48.dp)
                                    ) {
                                        Text("Choose Format")
                                    }
                                } else {
                                    Button(
                                        onClick = { viewModel.retryLastFetch() },
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("preview_retry_button")
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                }
                                OutlinedButton(
                                    onClick = handleBack,
                                    modifier = Modifier.weight(1f).height(48.dp)
                                ) {
                                    Text("Back")
                                }
                            }
                        }
                    }

                    is DownloadJobState.Error -> {
                        if (s.metadata != null) {
                            item { MetadataHeaderCard(metadata = s.metadata) }
                        }
                        item {
                            StatusBannerCard(
                                statusLabel = "Could Not Fetch Formats",
                                detail = s.message,
                                showProgress = false,
                                isError = true
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (s.metadata != null) {
                                    Button(
                                        onClick = { viewModel.restorePreviewOptions() },
                                        modifier = Modifier.weight(1f).height(48.dp)
                                    ) {
                                        Text("Choose Format")
                                    }
                                } else {
                                    Button(
                                        onClick = { viewModel.retryLastFetch() },
                                        modifier = Modifier.weight(1f).height(48.dp).testTag("preview_retry_button")
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                }
                                OutlinedButton(
                                    onClick = handleBack,
                                    modifier = Modifier.weight(1f).height(48.dp)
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
private fun QualitySelectorSheetContent(
    metadata: FetchedMediaMetadata,
    selectedOptionId: String,
    onSelect: (String) -> Unit,
    onConfirmDownload: () -> Unit
) {
    val videoOpts = metadata.options.filter { !it.isAudioOnly }
    val audioOpts = metadata.options.filter { it.isAudioOnly }
    val selectedOption = metadata.options.firstOrNull { it.id == selectedOptionId } ?: metadata.options.first()
    val maxHeight = metadata.options.filter { !it.isAudioOnly }.maxOfOrNull { it.height } ?: 0

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("quality_bottom_sheet"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Select Download Quality",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (maxHeight > 0) "Max available: ${maxHeight}p" else metadata.title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (videoOpts.isNotEmpty()) {
            item {
                Text(
                    text = "Video",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(videoOpts, key = { "sheet_${it.id}" }) { option ->
                QualityOptionRow(
                    option = option,
                    selected = option.id == selectedOptionId,
                    onClick = { onSelect(option.id) }
                )
            }
        }
        if (audioOpts.isNotEmpty()) {
            item {
                Text(
                    text = "Audio Only",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(audioOpts, key = { "sheet_${it.id}" }) { option ->
                QualityOptionRow(
                    option = option,
                    selected = option.id == selectedOptionId,
                    onClick = { onSelect(option.id) }
                )
            }
        }
        item {
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = onConfirmDownload,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("sheet_download_button")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Start Download (${selectedOption.label})")
            }
        }
    }
}

@Composable
private fun BackgroundTaskStatusCard(
    task: DownloadQueueEntity?,
    fallbackLabel: String,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (String, String) -> Unit,
    onShare: (String, String, String) -> Unit,
    onDone: () -> Unit
) {
    val status = task?.status ?: QueueStatus.QUEUED
    val isCompleted = status == QueueStatus.COMPLETED
    val isFailed = status == QueueStatus.FAILED
    val isPaused = status == QueueStatus.PAUSED || status == QueueStatus.PAUSED_BY_UPDATE
    val isActive = status in setOf(QueueStatus.QUEUED, QueueStatus.PREPARING, QueueStatus.DOWNLOADING, QueueStatus.MERGING)

    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                isCompleted -> MaterialTheme.colorScheme.primaryContainer
                isFailed -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surface
            }
        ),
        border = if (isCompleted || isFailed) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (isCompleted) "preview_completed_card" else "preview_background_card")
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isCompleted) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(
                        text = when (status) {
                            QueueStatus.QUEUED -> "Queued in Background"
                            QueueStatus.PREPARING -> "Preparing"
                            QueueStatus.DOWNLOADING -> "Downloading"
                            QueueStatus.MERGING -> "Merging Video & Audio"
                            QueueStatus.PAUSED_BY_UPDATE -> "Paused for App Update"
                            QueueStatus.PAUSED -> "Paused"
                            QueueStatus.COMPLETED -> "Completed"
                            QueueStatus.FAILED -> "Failed"
                            else -> "Cancelled"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = task?.formatLabel ?: fallbackLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isActive || isPaused) {
                val pct = task?.progressPercent ?: -1
                if (pct >= 0) {
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val meta = buildList {
                    if (pct >= 0) add("$pct%")
                    if (!task?.speedText.isNullOrBlank()) add(task!!.speedText)
                    if (!task?.etaText.isNullOrBlank()) add("ETA ${task!!.etaText}")
                }.joinToString(" · ")
                Text(
                    text = meta.ifBlank { "Runs safely in background even with screen locked" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isPaused) {
                        Button(onClick = onResume, modifier = Modifier.weight(1f).height(48.dp)) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Resume")
                        }
                    } else {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f).height(48.dp)) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pause")
                        }
                    }
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).height(48.dp)) {
                        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_cancel))
                    }
                }
                TextButton(onClick = onDone, modifier = Modifier.align(Alignment.End)) {
                    Text("Keep Downloading in Background")
                }
            } else if (isCompleted && task != null) {
                Text(
                    text = "${task.savedFileName} (${FormatUtils.formatFileSize(task.totalBytes)})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = "Download/Omnikit/${task.savedFileName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onOpen(task.savedUri, task.savedMimeType) },
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_open))
                    }
                    OutlinedButton(
                        onClick = { onShare(task.savedUri, task.savedMimeType, task.savedFileName) },
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_share))
                    }
                }
                TextButton(onClick = onDone, modifier = Modifier.align(Alignment.End)) {
                    Text("Done")
                }
            } else if (isFailed) {
                Text(
                    text = task?.errorMessage ?: "Download failed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Button(onClick = onResume, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("Retry Download")
                }
            }
        }
    }
}

@Composable
private fun MetadataHeaderCard(metadata: FetchedMediaMetadata) {
    val maxHeight = remember(metadata.options) {
        metadata.options.filter { !it.isAudioOnly }.maxOfOrNull { it.height } ?: 0
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preview_media_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!metadata.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = metadata.thumbnailUrl,
                    contentDescription = metadata.title,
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
                        .height(110.dp)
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
                        text = metadata.platform.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                if (metadata.durationSec > 0L) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = FormatUtils.formatDurationMs(metadata.durationSec * 1000L),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                if (maxHeight > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "Up to ${maxHeight}p",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Text(
                text = metadata.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (metadata.uploader.isNotBlank()) {
                Text(
                    text = metadata.uploader,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun QualityOptionRow(
    option: MediaQualityOption,
    selected: Boolean,
    onClick: () -> Unit
) {
    val icon = when {
        option.isAudioOnly -> Icons.Rounded.Audiotrack
        option.height >= 1080 -> Icons.Rounded.HighQuality
        else -> Icons.Rounded.Movie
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
            .testTag("format_option_${option.id}")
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
                    if (option.subtitle.isNotBlank()) add(option.subtitle)
                    if (option.approxSizeBytes > 0L) add("~${FormatUtils.formatFileSize(option.approxSizeBytes)}")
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
    isError: Boolean = false,
    extraNote: String? = null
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
            if (!extraNote.isNullOrBlank()) {
                Text(
                    text = extraNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (showProgress) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CancelFetchButton(onClick: () -> Unit) {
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
