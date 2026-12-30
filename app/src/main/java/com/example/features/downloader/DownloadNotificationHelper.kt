package com.example.features.downloader

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.MainActivity
import com.example.R
import java.io.File
import kotlin.math.abs

internal object DownloadNotificationHelper {
    const val CHANNEL_PROGRESS_ID = "omnikit_downloads_progress"
    private const val CHANNEL_COMPLETE_ID = "omnikit_downloads"
    const val FOREGROUND_NOTIFICATION_ID = 4100

    fun notificationIdForTask(taskId: String): Int {
        // Stable non-zero IDs away from FOREGROUND_NOTIFICATION_ID to prevent collisions
        return 10_000 + (abs(taskId.hashCode()) % 50_000)
    }

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            "Active Downloads",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live download progress, speed, and pause/cancel controls"
            setShowBadge(false)
        }
        val completeChannel = NotificationChannel(
            CHANNEL_COMPLETE_ID,
            "Completed Downloads",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifications when media downloads finish or fail"
        }
        manager.createNotificationChannel(progressChannel)
        manager.createNotificationChannel(completeChannel)
    }

    fun buildProgressNotification(
        context: Context,
        taskId: String,
        title: String,
        progressPercent: Int,
        speedText: String,
        etaText: String,
        isPaused: Boolean = false,
        statusOverride: String? = null
    ): Notification {
        ensureChannels(context)
        val openAppIntent = PendingIntent.getActivity(
            context,
            notificationIdForTask(taskId),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentLine = buildString {
            when {
                !statusOverride.isNullOrBlank() -> append(statusOverride)
                isPaused -> append("Paused")
                progressPercent >= 0 -> append("$progressPercent%")
                else -> append("Preparing...")
            }
            if (!isPaused && speedText.isNotBlank()) append(" · $speedText")
            if (!isPaused && etaText.isNotBlank()) append(" · ETA $etaText")
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title.ifBlank { "Omnikit Download" })
            .setContentText(contentLine)
            .setOnlyAlertOnce(true)
            .setOngoing(!isPaused)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent)

        if (!isPaused) {
            val indeterminate = progressPercent < 0
            builder.setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "Pause",
                serviceActionIntent(context, DownloadForegroundService.ACTION_PAUSE, taskId, 1)
            )
        } else {
            builder.setProgress(100, progressPercent.coerceIn(0, 100), false)
            builder.addAction(
                android.R.drawable.ic_media_play,
                "Resume",
                serviceActionIntent(context, DownloadForegroundService.ACTION_RESUME, taskId, 2)
            )
        }
        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Cancel",
            serviceActionIntent(context, DownloadForegroundService.ACTION_CANCEL, taskId, 3)
        )
        return builder.build()
    }

    fun updateTaskProgressNotification(
        context: Context,
        taskId: String,
        title: String,
        progressPercent: Int,
        speedText: String,
        etaText: String,
        isPaused: Boolean = false,
        statusOverride: String? = null
    ) {
        if (!hasPostNotificationPermission(context)) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = buildProgressNotification(
            context = context,
            taskId = taskId,
            title = title,
            progressPercent = progressPercent,
            speedText = speedText,
            etaText = etaText,
            isPaused = isPaused,
            statusOverride = statusOverride
        )
        manager.notify(FOREGROUND_NOTIFICATION_ID, notif)
    }

    fun showDownloadCompleteNotification(
        context: Context,
        fileName: String,
        playablePathOrUri: String,
        mimeType: String,
        taskId: String = fileName
    ) {
        if (!hasPostNotificationPermission(context)) return
        ensureChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val openIntent = runCatching {
            val uri = if (playablePathOrUri.startsWith("content://")) {
                Uri.parse(playablePathOrUri)
            } else {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    File(playablePathOrUri.removePrefix("file://"))
                )
            }
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "video/mp4" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrElse {
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val notifId = notificationIdForTask(taskId)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Download complete")
            .setContentText(fileName)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(notifId, notification)
    }

    fun showDownloadFailedNotification(
        context: Context,
        taskId: String,
        title: String,
        reason: String
    ) {
        if (!hasPostNotificationPermission(context)) return
        ensureChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notifId = notificationIdForTask(taskId)
        val retryIntent = serviceActionIntent(context, DownloadForegroundService.ACTION_RESUME, taskId, 4)

        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Download failed: ${title.take(32)}")
            .setContentText(reason.take(120))
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_popup_sync, "Retry", retryIntent)
            .build()

        manager.notify(notifId, notification)
    }

    fun showUpdateReadyNotification(
        context: Context,
        versionName: String,
        taskId: String
    ) {
        if (!hasPostNotificationPermission(context)) return
        ensureChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val openIntent = PendingIntent.getActivity(
            context,
            notificationIdForTask(taskId),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Omnikit v$versionName Ready")
            .setContentText("Tap to open Omnikit and install the verified update.")
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        manager.notify(notificationIdForTask(taskId), notification)
    }

    private fun serviceActionIntent(
        context: Context,
        action: String,
        taskId: String,
        salt: Int
    ): PendingIntent {
        val intent = Intent(context, DownloadForegroundService::class.java).apply {
            this.action = action
            putExtra(DownloadForegroundService.EXTRA_TASK_ID, taskId)
        }
        val reqCode = notificationIdForTask(taskId) * 10 + salt
        return PendingIntent.getService(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun hasPostNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
