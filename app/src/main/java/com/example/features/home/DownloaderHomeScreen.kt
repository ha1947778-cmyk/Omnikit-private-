package com.example.features.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.QueueStatus
import com.example.core.utils.FormatUtils
import com.example.features.downloader.MediaDownloaderEngine
import com.example.features.downloader.providers.MediaPlatform
import com.example.updater.UpdateManifest

@Composable
fun DownloaderHomeScreen(
    onStartDownload: (String) -> Unit,
    modifier: Modifier = Modifier,
    pendingUpdate: UpdateManifest? = null,
    onOpenUpdate: () -> Unit = {},
    queueItems: List<DownloadQueueEntity> = emptyList(),
    onPauseTask: (String) -> Unit = {},
    onResumeTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    onDeleteTask: (String) -> Unit = {},
    onClearFinished: () -> Unit = {},
    batteryPromptShown: Boolean = true,
    onBatteryPromptHandled: () -> Unit = {},
    incomingSharedUrl: String? = null,
    onSharedUrlConsumed: () -> Unit = {}
) {
    val context = LocalContext.current

    var urlInput by rememberSaveable { mutableStateOf("") }
    var submittedError by remember { mutableStateOf<String?>(null) }
    var askedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var pendingDeleteTask by remember { mutableStateOf<DownloadQueueEntity?>(null) }
    var showBatteryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(incomingSharedUrl) {
        if (!incomingSharedUrl.isNullOrBlank()) {
            val extracted = MediaDownloaderEngine.extractUrlFromInput(incomingSharedUrl)
            urlInput = extracted.ifBlank { incomingSharedUrl.trim() }
            submittedError = null
            onSharedUrlConsumed()
            onStartDownload(urlInput)
        }
    }

    val validation = remember(urlInput) {
        if (urlInput.isBlank()) null else MediaDownloaderEngine.validateAndClassifyUrl(urlInput)
    }

    val proceedWithDownload: () -> Unit = {
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        if (!batteryPromptShown && !ignoringOpt) {
            showBatteryDialog = true
        }
        onStartDownload(urlInput)
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        proceedWithDownload()
    }

    val submitDownload: () -> Unit = {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTapMs >= 450L) {
            val check = MediaDownloaderEngine.validateAndClassifyUrl(urlInput)
            if (!check.isValid) {
                submittedError = check.errorMessage ?: "Enter a valid HTTPS media link."
            } else {
                lastTapMs = now
                submittedError = null
                val needsNotificationPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !askedNotificationPermission &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED

                if (needsNotificationPrompt) {
                    askedNotificationPermission = true
                    runCatching {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }.onFailure {
                        proceedWithDownload()
                    }
                } else {
                    proceedWithDownload()
                }
            }
        }
    }

    if (showBatteryDialog) {
        AlertDialog(
            onDismissRequest = {
                showBatteryDialog = false
                onBatteryPromptHandled()
            },
            icon = { Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null) },
            title = { Text("Keep Downloads Running") },
            text = {
                Text(
                    "To prevent Android from pausing large downloads when the screen turns off, " +
                        "you can set Omnikit's battery usage to Unrestricted in Android Settings."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showBatteryDialog = false
                    onBatteryPromptHandled()
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }
                }) {
                    Text("Open Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showBatteryDialog = false
                    onBatteryPromptHandled()
                }) {
                    Text("Not Now")
                }
            }
        )
    }

    pendingDeleteTask?.let { task ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTask = null },
            title = { Text("Remove Download?") },
            text = {
                Text("Remove \"${task.title}\" from the queue and delete any temporary partial files?")
            },
            confirmButton = {
                Button(onClick = {
                    onDeleteTask(task.taskId)
                    pendingDeleteTask = null
                }) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTask = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Minimal Top Header: App Logo + Omnikit
        Row(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.ic_omnikit_foreground_1796032131590),
                    contentDescription = stringResource(R.string.app_name),
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (pendingUpdate != null) {
            Surface(
                onClick = onOpenUpdate,
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .testTag("home_update_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Omnikit v${pendingUpdate.versionName} Available",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Tap to update directly inside the app",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
            }
        }

        // Main Minimal Downloader Card Area
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.download_heading),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground
            )

            Text(
                text = stringResource(R.string.download_subheading),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Recognizable Platform Icons (TikTok, Facebook, Instagram)
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .testTag("home_platform_icons")
            ) {
                PlatformBadge(
                    label = "TikTok",
                    isHighlighted = validation?.isValid == true && validation.platform == MediaPlatform.TIKTOK
                ) {
                    TikTokGlyph(
                        mainColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }
                PlatformBadge(
                    label = "Facebook",
                    isHighlighted = validation?.isValid == true && validation.platform == MediaPlatform.FACEBOOK
                ) {
                    FacebookGlyph(modifier = Modifier.size(22.dp))
                }
                PlatformBadge(
                    label = "Instagram",
                    isHighlighted = validation?.isValid == true && validation.platform == MediaPlatform.INSTAGRAM
                ) {
                    InstagramGlyph(modifier = Modifier.size(22.dp))
                }
            }

            // Single URL Input Field with Explicit Paste Button
            OutlinedTextField(
                value = urlInput,
                onValueChange = {
                    urlInput = it
                    submittedError = null
                },
                placeholder = { Text(stringResource(R.string.download_input_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                FormatUtils.pasteFromClipboard(context)?.let { pasted ->
                                    val extracted = MediaDownloaderEngine.extractUrlFromInput(pasted)
                                    urlInput = extracted.ifBlank { pasted.trim() }
                                    submittedError = null
                                }
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("downloader_paste_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = stringResource(R.string.action_paste)
                            )
                        }
                        if (urlInput.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    urlInput = ""
                                    submittedError = null
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("downloader_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = stringResource(R.string.action_clear)
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submitDownload() }),
                isError = submittedError != null,
                supportingText = submittedError?.let { err ->
                    { Text(text = err, color = MaterialTheme.colorScheme.error) }
                },
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("downloader_url_input")
            )

            // Prominent Single Download CTA
            Button(
                onClick = submitDownload,
                enabled = urlInput.isNotBlank(),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("downloader_start_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.action_download),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (queueItems.isNotEmpty()) {
            Spacer(modifier = Modifier.height(22.dp))
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .testTag("home_download_queue"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Downloads (${queueItems.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (queueItems.any { it.status in setOf(QueueStatus.COMPLETED, QueueStatus.FAILED, QueueStatus.CANCELLED) }) {
                        TextButton(onClick = onClearFinished) {
                            Text("Clear Finished")
                        }
                    }
                }
                queueItems.take(8).forEach { task ->
                    QueueTaskCard(
                        task = task,
                        onPause = { onPauseTask(task.taskId) },
                        onResume = { onResumeTask(task.taskId) },
                        onCancel = { onCancelTask(task.taskId) },
                        onRequestDelete = { pendingDeleteTask = task },
                        onOpen = {
                            FormatUtils.openMedia(context, task.savedUri, task.savedMimeType)
                        },
                        onShare = {
                            FormatUtils.shareMedia(context, task.savedUri, task.savedMimeType, task.savedFileName)
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.65f, fill = false))
    }
}

@Composable
private fun QueueTaskCard(
    task: DownloadQueueEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRequestDelete: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit
) {
    val isActive = task.status in setOf(
        QueueStatus.QUEUED,
        QueueStatus.PREPARING,
        QueueStatus.DOWNLOADING,
        QueueStatus.MERGING
    )
    val isPaused = task.status == QueueStatus.PAUSED || task.status == QueueStatus.PAUSED_BY_UPDATE
    val isCompleted = task.status == QueueStatus.COMPLETED
    val isFailed = task.status == QueueStatus.FAILED

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("queue_item_${task.taskId}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        isCompleted && task.fileMissing -> "File moved or deleted · ${task.formatLabel}"
                        isCompleted -> "${task.formatLabel} · ${FormatUtils.formatFileSize(task.totalBytes)}"
                        isFailed -> task.errorMessage ?: "Download failed"
                        task.status == QueueStatus.PAUSED_BY_UPDATE -> "Paused for app update · Tap ▶ to resume"
                        isPaused -> "Paused · ${task.formatLabel}"
                        task.status == QueueStatus.MERGING -> "Merging video & audio..."
                        task.status == QueueStatus.QUEUED -> "Queued · ${task.formatLabel}"
                        task.status == QueueStatus.CANCELLED -> "Cancelled"
                        else -> buildList {
                            if (task.progressPercent >= 0) add("${task.progressPercent}%")
                            if (task.speedText.isNotBlank()) add(task.speedText)
                            if (task.etaText.isNotBlank()) add("ETA ${task.etaText}")
                        }.joinToString(" · ").ifBlank { "Starting..." }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isFailed || task.fileMissing) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isActive) {
                        IconButton(onClick = onPause, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.Pause, contentDescription = "Pause download")
                        }
                        IconButton(onClick = onCancel, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.Cancel, contentDescription = "Cancel download")
                        }
                    } else if (isPaused || isFailed) {
                        IconButton(onClick = onResume, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume download")
                        }
                        IconButton(onClick = onRequestDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete download")
                        }
                    } else if (isCompleted) {
                        if (!task.fileMissing) {
                            IconButton(onClick = onOpen, modifier = Modifier.minimumInteractiveComponentSize()) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open file")
                            }
                            IconButton(onClick = onShare, modifier = Modifier.minimumInteractiveComponentSize()) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share file")
                            }
                        }
                        IconButton(onClick = onRequestDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete record")
                        }
                    } else {
                        IconButton(onClick = onRequestDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove item")
                        }
                    }
                }
            }

            if (isActive || isPaused) {
                if (task.progressPercent >= 0) {
                    LinearProgressIndicator(
                        progress = { (task.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun PlatformBadge(
    label: String,
    isHighlighted: Boolean,
    iconContent: @Composable () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = if (isHighlighted) 2.dp else 1.dp,
                color = if (isHighlighted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            ),
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                iconContent()
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isHighlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
private fun TikTokGlyph(
    mainColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cyan = Color(0xFF25F4EE)
        val pink = Color(0xFFFE2C55)

        fun drawNote(offsetX: Float, offsetY: Float, color: Color) {
            val path = Path().apply {
                moveTo(w * 0.56f + offsetX, h * 0.16f + offsetY)
                lineTo(w * 0.56f + offsetX, h * 0.68f + offsetY)
                cubicTo(
                    w * 0.56f + offsetX, h * 0.84f + offsetY,
                    w * 0.30f + offsetX, h * 0.88f + offsetY,
                    w * 0.25f + offsetX, h * 0.72f + offsetY
                )
                cubicTo(
                    w * 0.22f + offsetX, h * 0.58f + offsetY,
                    w * 0.38f + offsetX, h * 0.50f + offsetY,
                    w * 0.50f + offsetX, h * 0.55f + offsetY
                )
                moveTo(w * 0.56f + offsetX, h * 0.22f + offsetY)
                cubicTo(
                    w * 0.62f + offsetX, h * 0.34f + offsetY,
                    w * 0.72f + offsetX, h * 0.38f + offsetY,
                    w * 0.80f + offsetX, h * 0.38f + offsetY
                )
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        drawNote(-w * 0.04f, -h * 0.03f, cyan)
        drawNote(w * 0.04f, h * 0.03f, pink)
        drawNote(0f, 0f, mainColor)
    }
}

@Composable
private fun FacebookGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawCircle(color = Color(0xFF1877F2))
        val path = Path().apply {
            moveTo(w * 0.56f, h * 0.86f)
            lineTo(w * 0.56f, h * 0.54f)
            lineTo(w * 0.68f, h * 0.54f)
            lineTo(w * 0.70f, h * 0.41f)
            lineTo(w * 0.56f, h * 0.41f)
            lineTo(w * 0.56f, h * 0.33f)
            cubicTo(w * 0.56f, h * 0.27f, w * 0.60f, h * 0.25f, w * 0.70f, h * 0.25f)
            lineTo(w * 0.70f, h * 0.14f)
            cubicTo(w * 0.50f, h * 0.12f, w * 0.42f, h * 0.20f, w * 0.42f, h * 0.33f)
            lineTo(w * 0.42f, h * 0.41f)
            lineTo(w * 0.31f, h * 0.41f)
            lineTo(w * 0.31f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.86f)
            close()
        }
        drawPath(path = path, color = Color.White)
    }
}

@Composable
private fun InstagramGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.10f)
        val accent = Color(0xFFE1306C)
        drawRoundRect(
            color = accent,
            topLeft = Offset(w * 0.10f, h * 0.10f),
            size = Size(w * 0.80f, h * 0.80f),
            cornerRadius = CornerRadius(w * 0.24f, h * 0.24f),
            style = stroke
        )
        drawCircle(
            color = accent,
            radius = w * 0.19f,
            center = Offset(w * 0.50f, h * 0.50f),
            style = stroke
        )
        drawCircle(
            color = accent,
            radius = w * 0.055f,
            center = Offset(w * 0.72f, h * 0.28f)
        )
    }
}
