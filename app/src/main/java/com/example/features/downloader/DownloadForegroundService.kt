package com.example.features.downloader

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.OmnikitApplication
import com.example.core.database.DownloadQueueEntity
import com.example.core.database.QueueStatus
import com.example.core.network.NetworkClients
import com.example.features.downloader.providers.MediaPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedOrCancelled = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var currentTaskId: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val queueRepo by lazy {
        (application as OmnikitApplication).container.downloadQueueRepository
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadNotificationHelper.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_PROCESS_QUEUE
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)

        promoteToForeground(taskId)

        when (action) {
            ACTION_PAUSE -> {
                if (!taskId.isNullOrBlank()) {
                    pausedOrCancelled.add(taskId)
                    YtDlpEngine.cancelProcess(taskId)
                    activeJobs[taskId]?.cancel()
                    serviceScope.launch {
                        queueRepo.markPaused(taskId)
                        maybeStopIfIdle()
                    }
                }
            }
            ACTION_CANCEL -> {
                if (!taskId.isNullOrBlank()) {
                    pausedOrCancelled.add(taskId)
                    YtDlpEngine.cancelProcess(taskId)
                    activeJobs[taskId]?.cancel()
                    serviceScope.launch {
                        queueRepo.markCancelled(taskId, cleanPartialFiles = true)
                        maybeStopIfIdle()
                    }
                }
            }
            ACTION_RESUME -> {
                if (!taskId.isNullOrBlank()) {
                    pausedOrCancelled.remove(taskId)
                    serviceScope.launch {
                        queueRepo.markQueued(taskId)
                        drainQueue()
                    }
                } else {
                    serviceScope.launch { drainQueue() }
                }
            }
            else -> {
                if (!taskId.isNullOrBlank()) {
                    pausedOrCancelled.remove(taskId)
                }
                serviceScope.launch { drainQueue() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Android foreground service timeout reached; saving state and scheduling WorkManager fallback")
        val runningId = currentTaskId
        if (!runningId.isNullOrBlank()) {
            pausedOrCancelled.add(runningId)
            YtDlpEngine.cancelProcess(runningId)
            activeJobs[runningId]?.cancel()
            serviceScope.launch {
                queueRepo.markQueued(runningId)
                enqueueWorkManagerFallback(this@DownloadForegroundService)
            }
        } else {
            enqueueWorkManagerFallback(this)
        }
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun promoteToForeground(taskId: String?) {
        val notification = DownloadNotificationHelper.buildProgressNotification(
            context = this,
            taskId = taskId ?: "queue",
            title = "Omnikit Downloader",
            progressPercent = -1,
            speedText = "",
            etaText = "",
            statusOverride = "Preparing download queue..."
        )
        runCatching {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                DownloadNotificationHelper.FOREGROUND_NOTIFICATION_ID,
                notification,
                type
            )
        }.onFailure { err ->
            Log.e(TAG, "startForeground failed; scheduling WorkManager fallback", err)
            enqueueWorkManagerFallback(this)
        }
    }

    private suspend fun drainQueue() {
        queueMutex.withLock {
            if (activeJobs.values.any { it.isActive }) return
            val job = serviceScope.launch {
                acquireLocks()
                try {
                    while (true) {
                        val next = queueRepo.getActiveTasks().firstOrNull {
                            !pausedOrCancelled.contains(it.taskId)
                        } ?: break
                        currentTaskId = next.taskId
                        runSingleTask(next)
                        currentTaskId = null
                    }
                } finally {
                    currentTaskId = null
                    releaseLocks()
                    maybeStopIfIdle()
                }
            }
            activeJobs["__runner__"] = job
        }
    }

    private suspend fun runSingleTask(task: DownloadQueueEntity) {
        val taskId = task.taskId
        val thisJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        if (thisJob != null) activeJobs[taskId] = thisJob

        try {
            queueRepo.updateProgress(
                taskId = taskId,
                status = QueueStatus.PREPARING,
                progressPercent = -1,
                downloadedBytes = task.downloadedBytes,
                totalBytes = task.totalBytes,
                speedText = "",
                etaText = ""
            )
            DownloadNotificationHelper.updateTaskProgressNotification(
                context = this,
                taskId = taskId,
                title = task.title,
                progressPercent = -1,
                speedText = "",
                etaText = "",
                statusOverride = "Starting..."
            )

            val savedResult = if (task.isDirectFile) {
                runDirectDownload(task)
            } else {
                runYtDlpDownload(task)
            }

            if (pausedOrCancelled.contains(taskId)) {
                return
            }

            savedResult.onSuccess { saved ->
                queueRepo.markCompleted(task, saved)
                DownloadNotificationHelper.showDownloadCompleteNotification(
                    context = this,
                    fileName = saved.fileName,
                    playablePathOrUri = saved.playablePathOrUri,
                    mimeType = saved.mimeType,
                    taskId = taskId
                )
            }.onFailure { err ->
                if (pausedOrCancelled.contains(taskId) || err is CancellationException) {
                    return@onFailure
                }
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "Download failed."
                queueRepo.markFailed(taskId, msg)
                DownloadNotificationHelper.showDownloadFailedNotification(
                    context = this,
                    taskId = taskId,
                    title = task.title,
                    reason = msg
                )
            }
        } catch (e: CancellationException) {
            if (!pausedOrCancelled.contains(taskId)) {
                queueRepo.markPaused(taskId)
            }
            throw e
        } finally {
            activeJobs.remove(taskId)
        }
    }

    private suspend fun runDirectDownload(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val ext = task.outputContainer.ifBlank { "mp4" }
        val baseName = MediaDownloaderEngine.buildSanitizedBaseName(
            platform = MediaPlatform.DIRECT,
            authorHandle = null,
            title = task.title
        )
        val partFile = File(workDir, "$baseName.$ext.part")
        queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, task.eTag, task.totalBytes)

        var lastUiUpdate = 0L
        val dlResult = DirectResumeDownloader.downloadWithResume(
            client = NetworkClients.okHttpClient,
            url = task.url,
            targetPartFile = partFile,
            expectedETag = task.eTag,
            onMetaDiscovered = { eTag, total ->
                serviceScope.launch {
                    queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, eTag, total)
                }
            },
            onProgress = { progress ->
                val now = System.currentTimeMillis()
                if (now - lastUiUpdate >= 350L || progress.percent >= 100) {
                    lastUiUpdate = now
                    serviceScope.launch {
                        queueRepo.updateProgress(
                            taskId = task.taskId,
                            status = QueueStatus.DOWNLOADING,
                            progressPercent = progress.percent,
                            downloadedBytes = progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            speedText = progress.speedText,
                            etaText = progress.etaText
                        )
                    }
                    DownloadNotificationHelper.updateTaskProgressNotification(
                        context = this,
                        taskId = task.taskId,
                        title = task.title,
                        progressPercent = progress.percent,
                        speedText = progress.speedText,
                        etaText = progress.etaText
                    )
                }
            }
        )

        return dlResult.mapCatching { downloaded ->
            val resolvedMime = downloaded.mimeType.takeIf { it != "application/octet-stream" }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "video/mp4"
            val finalExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolvedMime) ?: ext
            val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                context = this,
                sourceFile = downloaded.file,
                desiredFileName = "$baseName.$finalExt",
                mimeType = resolvedMime
            )
            workDir.deleteRecursively()
            saved
        }
    }

    private suspend fun runYtDlpDownload(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
            ?: MediaPlatform.DIRECT
        val fileStem = MediaDownloaderEngine.buildSanitizedBaseName(
            platform = platform,
            authorHandle = null,
            title = task.title
        )
        queueRepo.updateResumeMeta(
            task.taskId,
            File(workDir, "$fileStem.${task.outputContainer}.part").absolutePath,
            "",
            task.totalBytes
        )

        val request = YtDlpEngine.buildDownloadRequest(
            url = task.url,
            outputDir = workDir,
            fileStem = fileStem,
            formatSelector = task.formatSelector,
            outputContainer = task.outputContainer,
            isAudioOnly = task.isAudioOnly,
            audioBitrateKbps = task.audioBitrateKbps
        )

        var lastUiUpdate = 0L
        val execRes = YtDlpEngine.executeDownload(
            context = this,
            processId = task.taskId,
            request = request,
            onProgress = { p ->
                if (pausedOrCancelled.contains(task.taskId)) return@executeDownload
                val now = System.currentTimeMillis()
                if (now - lastUiUpdate >= 350L || p.isMerging || p.percent >= 100) {
                    lastUiUpdate = now
                    val status = if (p.isMerging) QueueStatus.MERGING else QueueStatus.DOWNLOADING
                    serviceScope.launch {
                        queueRepo.updateProgress(
                            taskId = task.taskId,
                            status = status,
                            progressPercent = p.percent,
                            downloadedBytes = task.downloadedBytes,
                            totalBytes = task.totalBytes,
                            speedText = p.speedText,
                            etaText = p.etaText
                        )
                    }
                    DownloadNotificationHelper.updateTaskProgressNotification(
                        context = this,
                        taskId = task.taskId,
                        title = task.title,
                        progressPercent = p.percent,
                        speedText = p.speedText,
                        etaText = p.etaText,
                        statusOverride = if (p.isMerging) "Merging audio & video..." else null
                    )
                }
            }
        )

        if (execRes.isFailure) {
            return Result.failure(execRes.exceptionOrNull() ?: IllegalStateException("Download failed."))
        }

        val produced = workDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".aria2") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: return Result.failure(IllegalStateException("Output file was not produced."))

        val ext = produced.extension.lowercase().ifBlank { task.outputContainer.ifBlank { "mp4" } }
        val mime = when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus" -> "audio/ogg"
            "webm" -> if (task.isAudioOnly) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
        }

        return runCatching {
            val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                context = this,
                sourceFile = produced,
                desiredFileName = "$fileStem.$ext",
                mimeType = mime
            )
            workDir.deleteRecursively()
            saved
        }
    }

    private suspend fun maybeStopIfIdle() {
        val remaining = queueRepo.getActiveTasks().filterNot { pausedOrCancelled.contains(it.taskId) }
        if (remaining.isEmpty() && currentTaskId == null) {
            releaseLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null) {
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Omnikit:DownloadWakeLock")
                    ?.apply { setReferenceCounted(false) }
            }
            wakeLock?.takeIf { !it.isHeld }?.acquire(30 * 60 * 1000L) // 30-min safety ceiling
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Omnikit:DownloadWifiLock")
                    ?.apply { setReferenceCounted(false) }
            }
            wifiLock?.takeIf { !it.isHeld }?.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
    }

    override fun onDestroy() {
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadFgService"
        const val ACTION_PROCESS_QUEUE = "com.example.omnikit.ACTION_PROCESS_QUEUE"
        const val ACTION_PAUSE = "com.example.omnikit.ACTION_PAUSE"
        const val ACTION_RESUME = "com.example.omnikit.ACTION_RESUME"
        const val ACTION_CANCEL = "com.example.omnikit.ACTION_CANCEL"
        const val EXTRA_TASK_ID = "extra_task_id"

        fun startOrEnqueue(context: Context, taskId: String? = null) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_PROCESS_QUEUE
                if (!taskId.isNullOrBlank()) putExtra(EXTRA_TASK_ID, taskId)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service start blocked; scheduling WorkManager fallback", e)
                } else {
                    Log.w(TAG, "startForegroundService failed; scheduling WorkManager fallback", e)
                }
                enqueueWorkManagerFallback(context)
            }
        }

        fun sendAction(context: Context, action: String, taskId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                this.action = action
                putExtra(EXTRA_TASK_ID, taskId)
            }
            try {
                if (action == ACTION_RESUME) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                if (action == ACTION_RESUME) {
                    enqueueWorkManagerFallback(context)
                }
            }
        }

        fun enqueueWorkManagerFallback(context: Context) {
            val request = OneTimeWorkRequestBuilder<DownloadResumeWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "omnikit_download_resume",
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
