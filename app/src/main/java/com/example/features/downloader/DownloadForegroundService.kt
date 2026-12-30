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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val activeTaskJobs = ConcurrentHashMap<String, Job>()
    private val pausedOrCancelled = ConcurrentHashMap.newKeySet<String>()
    private var runnerJob: Job? = null

    @Volatile
    private var currentTaskId: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val container by lazy { (application as OmnikitApplication).container }
    private val queueRepo by lazy { container.downloadQueueRepository }
    private val extractorClient by lazy { container.remoteExtractorClient }
    private val updateManager by lazy { container.apkUpdateManager }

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
                    activeTaskJobs[taskId]?.cancel()
                    serviceScope.launch {
                        queueRepo.markPaused(taskId)
                        maybeStopIfIdle()
                    }
                }
            }
            ACTION_PAUSE_ALL_FOR_UPDATE -> {
                serviceScope.launch {
                    val activeMedia = queueRepo.getActiveTasks().filter { !it.isAppUpdate && it.taskId != taskId }
                    activeMedia.forEach {
                        pausedOrCancelled.add(it.taskId)
                        activeTaskJobs[it.taskId]?.cancel()
                    }
                    queueRepo.pauseAllMediaForUpdate(excludeTaskId = taskId.orEmpty())
                    maybeStopIfIdle()
                }
            }
            ACTION_CANCEL -> {
                if (!taskId.isNullOrBlank()) {
                    pausedOrCancelled.add(taskId)
                    activeTaskJobs[taskId]?.cancel()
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
            ACTION_RESUME_AFTER_UPDATE -> {
                serviceScope.launch {
                    val pausedByUpdate = queueRepo.getPausedByUpdateTasks()
                    pausedByUpdate.forEach { pausedOrCancelled.remove(it.taskId) }
                    if (pausedByUpdate.isNotEmpty()) {
                        queueRepo.requeuePausedByUpdate()
                        drainQueue()
                    } else {
                        maybeStopIfIdle()
                    }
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
        Log.w(TAG, "Android foreground service timeout reached; saving byte offsets and scheduling WorkManager fallback")
        val runningIds = activeTaskJobs.keys.toList()
        runningIds.forEach { id ->
            pausedOrCancelled.add(id)
            activeTaskJobs[id]?.cancel()
        }
        serviceScope.launch {
            val active = queueRepo.getActiveTasks()
            active.forEach { task ->
                queueRepo.flushByteOffsetsToDb(task)
                queueRepo.markQueued(task.taskId)
            }
            enqueueWorkManagerFallback(this@DownloadForegroundService)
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
            if (runnerJob?.isActive == true) return
            runnerJob = serviceScope.launch {
                acquireLocks()
                try {
                    while (true) {
                        val next = queueRepo.getActiveTasks().firstOrNull {
                            !pausedOrCancelled.contains(it.taskId)
                        } ?: break
                        currentTaskId = next.taskId
                        val taskJob = launch {
                            runSingleTask(next)
                        }
                        activeTaskJobs[next.taskId] = taskJob
                        // Wait cleanly for this task job even if cancelled via Pause/Cancel
                        taskJob.join()
                        activeTaskJobs.remove(next.taskId)
                        currentTaskId = null
                    }
                } finally {
                    currentTaskId = null
                    releaseLocks()
                    runnerJob = null
                    maybeStopIfIdle()
                }
            }
        }
    }

    private suspend fun runSingleTask(task: DownloadQueueEntity) {
        val taskId = task.taskId
        try {
            queueRepo.updateProgress(
                taskId = taskId,
                status = QueueStatus.PREPARING,
                progressPercent = task.progressPercent,
                downloadedBytes = task.downloadedBytes,
                totalBytes = task.totalBytes,
                speedText = "",
                etaText = ""
            )
            DownloadNotificationHelper.updateTaskProgressNotification(
                context = this,
                taskId = taskId,
                title = task.title,
                progressPercent = task.progressPercent,
                speedText = "",
                etaText = "",
                statusOverride = if (task.isAppUpdate) "Preparing app update..." else "Starting..."
            )

            // Re-fetch expired signed CDN URL automatically when flagged after an app update
            var workingTask = task
            if (!workingTask.isAppUpdate && workingTask.needsRefetchOnResume) {
                workingTask = refetchUrlsIfPossible(workingTask) ?: workingTask
            }

            val savedResult = executeWithSingleRefetchRetry(workingTask)

            if (pausedOrCancelled.contains(taskId)) {
                queueRepo.flushByteOffsetsToDb(workingTask)
                return
            }

            savedResult.onSuccess { saved ->
                queueRepo.markCompleted(workingTask, saved)
                if (workingTask.isAppUpdate) {
                    DownloadNotificationHelper.showUpdateReadyNotification(
                        context = this,
                        versionName = workingTask.targetVersionName.ifBlank { workingTask.title },
                        taskId = taskId
                    )
                } else {
                    DownloadNotificationHelper.showDownloadCompleteNotification(
                        context = this,
                        fileName = saved.fileName,
                        playablePathOrUri = saved.playablePathOrUri,
                        mimeType = saved.mimeType,
                        taskId = taskId
                    )
                }
            }.onFailure { err ->
                if (pausedOrCancelled.contains(taskId) || err is CancellationException) {
                    queueRepo.flushByteOffsetsToDb(workingTask)
                    return@onFailure
                }
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "Download failed."
                queueRepo.markFailed(taskId, msg)
                DownloadNotificationHelper.showDownloadFailedNotification(
                    context = this,
                    taskId = taskId,
                    title = workingTask.title,
                    reason = msg
                )
            }
        } catch (e: CancellationException) {
            queueRepo.flushByteOffsetsToDb(task)
            if (!pausedOrCancelled.contains(taskId)) {
                queueRepo.markPaused(taskId)
            }
            throw e
        }
    }

    private suspend fun executeWithSingleRefetchRetry(
        task: DownloadQueueEntity
    ): Result<DownloadSavedResult> {
        val firstAttempt = dispatchTaskExecution(task)
        val firstError = firstAttempt.exceptionOrNull()
        if (firstAttempt.isSuccess || firstError !is UrlExpiredException || task.isAppUpdate) {
            return firstAttempt
        }
        if (pausedOrCancelled.contains(task.taskId)) return firstAttempt

        Log.i(TAG, "CDN URL expired (${firstError.httpCode}) for ${task.taskId}; refreshing signed URL...")
        DownloadNotificationHelper.updateTaskProgressNotification(
            context = this,
            taskId = task.taskId,
            title = task.title,
            progressPercent = task.progressPercent,
            speedText = "",
            etaText = "",
            statusOverride = "Refreshing expired download link..."
        )
        val refreshed = refetchUrlsIfPossible(task) ?: return firstAttempt
        return dispatchTaskExecution(refreshed)
    }

    private suspend fun dispatchTaskExecution(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        return when {
            task.isAppUpdate -> runAppUpdateDownload(task)
            !task.isAudioOnly && task.audioUrl.isNotBlank() -> runAdaptiveMuxedDownload(task)
            else -> runSingleStreamDownload(task)
        }
    }

    private suspend fun refetchUrlsIfPossible(task: DownloadQueueEntity): DownloadQueueEntity? {
        if (task.isAppUpdate || task.url.isBlank()) return null
        val freshMeta = extractorClient.fetchMediaInfo(task.url).getOrNull() ?: return null
        val matched = freshMeta.options.firstOrNull { it.id == task.formatId }
            ?: freshMeta.options.firstOrNull {
                it.isAudioOnly == task.isAudioOnly && it.outputContainer.equals(task.outputContainer, ignoreCase = true)
            }
            ?: freshMeta.options.firstOrNull()
            ?: return null
        val newVideoUrl = matched.directUrl.orEmpty().ifBlank { return null }
        val newAudioUrl = matched.audioUrl.orEmpty()
        queueRepo.updateRefreshedUrls(
            taskId = task.taskId,
            resolvedUrl = newVideoUrl,
            audioUrl = newAudioUrl,
            acceptRanges = matched.acceptRanges
        )
        return task.copy(
            resolvedUrl = newVideoUrl,
            audioUrl = newAudioUrl,
            acceptRanges = matched.acceptRanges,
            needsRefetchOnResume = false
        )
    }

    private suspend fun runAppUpdateDownload(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        val updatesDir = File(filesDir, "updates").apply { mkdirs() }
        val versionName = task.targetVersionName.ifBlank { "latest" }
        val targetApk = File(updatesDir, "Omnikit-v$versionName.apk")
        val partFile = File(updatesDir, "Omnikit-v$versionName.apk.part")
        queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, task.eTag, task.totalBytes)

        var lastUiUpdate = 0L
        val dlResult = DirectResumeDownloader.downloadWithResume(
            client = NetworkClients.downloadClient,
            url = task.resolvedUrl.ifBlank { task.url },
            targetPartFile = partFile,
            expectedETag = task.eTag,
            allowMultiRange = true,
            onMetaDiscovered = { eTag, total ->
                serviceScope.launch {
                    queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, eTag, total)
                }
            },
            onProgress = { progress ->
                val now = System.currentTimeMillis()
                if (now - lastUiUpdate >= 300L || progress.percent >= 100) {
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
            if (targetApk.exists()) targetApk.delete()
            if (!downloaded.file.renameTo(targetApk)) {
                downloaded.file.copyTo(targetApk, overwrite = true)
                downloaded.file.delete()
            }
            val verified = updateManager.verifyReadyApkFile(
                apkFile = targetApk,
                expectedSha256 = task.expectedSha256,
                expectedSizeBytes = if (task.totalBytes > 0L) task.totalBytes else -1L,
                expectedMinVersionCode = task.targetVersionCode
            ).getOrThrow()

            DownloadSavedResult(
                fileName = verified.name,
                playablePathOrUri = verified.absolutePath,
                mimeType = "application/vnd.android.package-archive",
                sizeBytes = verified.length(),
                displayLocation = verified.absolutePath
            )
        }
    }

    private suspend fun runSingleStreamDownload(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val ext = task.outputContainer.ifBlank { if (task.isAudioOnly) "mp3" else "mp4" }
        val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
            ?: MediaPlatform.DIRECT
        val baseName = MediaDownloaderEngine.buildSanitizedBaseName(
            platform = platform,
            authorHandle = null,
            title = task.title
        )
        val partFile = File(workDir, "$baseName.$ext.part")
        queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, task.eTag, task.totalBytes)

        var lastUiUpdate = 0L
        val dlResult = DirectResumeDownloader.downloadWithResume(
            client = NetworkClients.downloadClient,
            url = task.resolvedUrl.ifBlank { task.url },
            targetPartFile = partFile,
            expectedETag = task.eTag,
            allowMultiRange = task.acceptRanges || task.isDirectFile,
            onMetaDiscovered = { eTag, total ->
                serviceScope.launch {
                    queueRepo.updateResumeMeta(task.taskId, partFile.absolutePath, eTag, total)
                }
            },
            onProgress = { progress ->
                val now = System.currentTimeMillis()
                if (now - lastUiUpdate >= 300L || progress.percent >= 100) {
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
            val resolvedMime = when (ext.lowercase()) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "opus", "ogg" -> "audio/ogg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "webm" -> if (task.isAudioOnly) "audio/webm" else "video/webm"
                "mkv" -> "video/x-matroska"
                "mp4" -> "video/mp4"
                else -> downloaded.mimeType.takeIf { it != "application/octet-stream" }
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: "application/octet-stream"
            }
            val finalExt = ext.ifBlank {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(resolvedMime) ?: "mp4"
            }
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

    /**
     * Downloads adaptive video + audio streams in parallel using OkHttp multi-range chunks,
     * then merges them locally in 0 MB using Android's built-in MediaExtractor + MediaMuxer.
     */
    private suspend fun runAdaptiveMuxedDownload(task: DownloadQueueEntity): Result<DownloadSavedResult> {
        val workDir = queueRepo.taskWorkDir(task.taskId)
        val platform = MediaPlatform.entries.firstOrNull { it.label.equals(task.platform, true) }
            ?: MediaPlatform.DIRECT
        val baseName = MediaDownloaderEngine.buildSanitizedBaseName(
            platform = platform,
            authorHandle = null,
            title = task.title
        )
        val videoPart = File(workDir, "${baseName}_video.mp4.part")
        val audioPart = File(workDir, "${baseName}_audio.m4a.part")
        val mergedFile = File(workDir, "$baseName.mp4")

        queueRepo.updateResumeMeta(task.taskId, videoPart.absolutePath, task.eTag, task.totalBytes)
        queueRepo.updateAudioResumeMeta(task.taskId, audioPart.absolutePath, task.audioETag, task.audioTotalBytes)

        val videoBytes = AtomicLong(if (videoPart.exists()) videoPart.length() else 0L)
        val audioBytes = AtomicLong(if (audioPart.exists()) audioPart.length() else 0L)
        val videoTotal = AtomicLong(if (task.totalBytes > 0L) task.totalBytes else -1L)
        val audioTotal = AtomicLong(if (task.audioTotalBytes > 0L) task.audioTotalBytes else -1L)
        val lastUiUpdate = AtomicLong(0L)

        fun reportCombinedProgress(speedLabel: String, etaLabel: String) {
            val now = System.currentTimeMillis()
            val prev = lastUiUpdate.get()
            if (now - prev < 350L || !lastUiUpdate.compareAndSet(prev, now)) return
            val dl = videoBytes.get() + audioBytes.get()
            val vt = videoTotal.get()
            val at = audioTotal.get()
            val tot = if (vt > 0L && at > 0L) vt + at else if (vt > 0L) vt else -1L
            val pct = if (tot > 0L) ((dl * 100L) / tot).toInt().coerceIn(0, 99) else -1
            serviceScope.launch {
                queueRepo.updateProgress(
                    taskId = task.taskId,
                    status = QueueStatus.DOWNLOADING,
                    progressPercent = pct,
                    downloadedBytes = dl,
                    totalBytes = tot,
                    speedText = speedLabel,
                    etaText = etaLabel
                )
            }
            DownloadNotificationHelper.updateTaskProgressNotification(
                context = this,
                taskId = task.taskId,
                title = task.title,
                progressPercent = pct,
                speedText = speedLabel,
                etaText = etaLabel
            )
        }

        val pairResult = runCatching {
            coroutineScope {
                val videoJob = async {
                    DirectResumeDownloader.downloadWithResume(
                        client = NetworkClients.downloadClient,
                        url = task.resolvedUrl.ifBlank { task.url },
                        targetPartFile = videoPart,
                        expectedETag = task.eTag,
                        allowMultiRange = task.acceptRanges,
                        onMetaDiscovered = { eTag, total ->
                            if (total > 0L) videoTotal.set(total)
                            serviceScope.launch {
                                queueRepo.updateResumeMeta(task.taskId, videoPart.absolutePath, eTag, total)
                            }
                        },
                        onProgress = { p ->
                            videoBytes.set(p.downloadedBytes)
                            if (p.totalBytes > 0L) videoTotal.set(p.totalBytes)
                            reportCombinedProgress(p.speedText, p.etaText)
                        }
                    ).getOrThrow()
                }
                val audioJob = async {
                    DirectResumeDownloader.downloadWithResume(
                        client = NetworkClients.downloadClient,
                        url = task.audioUrl,
                        targetPartFile = audioPart,
                        expectedETag = task.audioETag,
                        allowMultiRange = true,
                        onMetaDiscovered = { eTag, total ->
                            if (total > 0L) audioTotal.set(total)
                            serviceScope.launch {
                                queueRepo.updateAudioResumeMeta(task.taskId, audioPart.absolutePath, eTag, total)
                            }
                        },
                        onProgress = { p ->
                            audioBytes.set(p.downloadedBytes)
                            if (p.totalBytes > 0L) audioTotal.set(p.totalBytes)
                            reportCombinedProgress(p.speedText, p.etaText)
                        }
                    ).getOrThrow()
                }
                Pair(videoJob.await(), audioJob.await())
            }
        }

        if (pairResult.isFailure) {
            return Result.failure(pairResult.exceptionOrNull() ?: IllegalStateException("Stream download failed."))
        }
        val (videoDl, audioDl) = pairResult.getOrThrow()

        // Mux on-device with zero FFmpeg bloat
        queueRepo.updateProgress(
            taskId = task.taskId,
            status = QueueStatus.MERGING,
            progressPercent = 99,
            downloadedBytes = videoDl.totalBytes + audioDl.totalBytes,
            totalBytes = videoDl.totalBytes + audioDl.totalBytes,
            speedText = "",
            etaText = ""
        )
        DownloadNotificationHelper.updateTaskProgressNotification(
            context = this,
            taskId = task.taskId,
            title = task.title,
            progressPercent = 99,
            speedText = "",
            etaText = "",
            statusOverride = "Merging video & audio..."
        )

        val muxResult = NativeMediaMerger.muxVideoAndAudio(
            videoFile = videoDl.file,
            audioFile = audioDl.file,
            outputFile = mergedFile
        )

        return if (muxResult.isSuccess) {
            runCatching {
                val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                    context = this,
                    sourceFile = mergedFile,
                    desiredFileName = "$baseName.mp4",
                    mimeType = "video/mp4"
                )
                workDir.deleteRecursively()
                saved
            }
        } else {
            // Incompatible WebM/Opus fallback: save the video stream cleanly rather than crashing
            val muxErr = muxResult.exceptionOrNull()
            if (muxErr is UnsupportedOperationException) {
                runCatching {
                    val fallbackExt = if (videoDl.mimeType.contains("webm")) "webm" else "mp4"
                    val fallbackMime = if (fallbackExt == "webm") "video/webm" else "video/mp4"
                    val saved = MediaDownloaderEngine.saveToOmnikitDownloads(
                        context = this,
                        sourceFile = videoDl.file,
                        desiredFileName = "$baseName.$fallbackExt",
                        mimeType = fallbackMime
                    )
                    workDir.deleteRecursively()
                    saved
                }
            } else {
                Result.failure(muxErr ?: IllegalStateException("Failed to merge audio and video."))
            }
        }
    }

    private suspend fun maybeStopIfIdle() {
        val remaining = queueRepo.getActiveTasks().filterNot { pausedOrCancelled.contains(it.taskId) }
        if (remaining.isEmpty() && currentTaskId == null && activeTaskJobs.isEmpty()) {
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
            wakeLock?.takeIf { !it.isHeld }?.acquire(30 * 60 * 1000L)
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
        const val ACTION_PAUSE_ALL_FOR_UPDATE = "com.example.omnikit.ACTION_PAUSE_ALL_FOR_UPDATE"
        const val ACTION_RESUME_AFTER_UPDATE = "com.example.omnikit.ACTION_RESUME_AFTER_UPDATE"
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

        fun sendAction(context: Context, action: String, taskId: String = "") {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                this.action = action
                if (taskId.isNotBlank()) putExtra(EXTRA_TASK_ID, taskId)
            }
            try {
                if (action == ACTION_RESUME || action == ACTION_RESUME_AFTER_UPDATE) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                if (action == ACTION_RESUME || action == ACTION_RESUME_AFTER_UPDATE) {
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
