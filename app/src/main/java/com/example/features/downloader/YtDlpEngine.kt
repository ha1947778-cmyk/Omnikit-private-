package com.example.features.downloader

import android.content.Context
import android.util.Log
import com.example.features.downloader.providers.MediaPlatform
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed interface YtDlpEngineState {
    data object Idle : YtDlpEngineState
    data object Initializing : YtDlpEngineState
    data class Ready(val ffmpegReady: Boolean, val aria2cReady: Boolean) : YtDlpEngineState
    data class Error(val message: String) : YtDlpEngineState
}

data class YtDlpProgress(
    val percent: Int, // -1 means indeterminate
    val speedText: String = "",
    val etaText: String = "",
    val isMerging: Boolean = false
)

enum class ExtractorChannel(val label: String) {
    STABLE("Stable"),
    NIGHTLY("Nightly")
}

data class ParsedFormatInfo(
    val formatId: String,
    val ext: String,
    val vcodec: String?,
    val acodec: String?,
    val width: Int,
    val height: Int,
    val fps: Int,
    val fileSizeBytes: Long,
    val abrKbps: Int,
    val tbrKbps: Int
)

data class MediaQualityOption(
    val id: String,
    val label: String,
    val subLabel: String,
    val qualityBadge: String,
    val formatSelector: String,
    val outputContainer: String,
    val mimeType: String,
    val approxSizeBytes: Long = -1L,
    val height: Int = 0,
    val fps: Int = 0,
    val codecLabel: String = "",
    val isAudioOnly: Boolean = false,
    val audioBitrateKbps: Int = 0,
    val isDirectFile: Boolean = false,
    val directUrl: String? = null
)

data class FetchedMediaMetadata(
    val sourceUrl: String,
    val platform: MediaPlatform,
    val title: String,
    val authorHandle: String?,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val maxHeight: Int,
    val options: List<MediaQualityOption>,
    val isDirectFile: Boolean = false
)

object YtDlpEngine {
    private const val TAG = "YtDlpEngine"

    private val initMutex = Mutex()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _engineState = MutableStateFlow<YtDlpEngineState>(YtDlpEngineState.Idle)
    val engineState: StateFlow<YtDlpEngineState> = _engineState.asStateFlow()

    @Volatile
    private var ffmpegReady: Boolean = false

    @Volatile
    private var aria2cReady: Boolean = false

    private val speedRegex = Regex("""at\s+([0-9.]+[KMGTP]?i?B/s)""", RegexOption.IGNORE_CASE)
    private val etaRegex = Regex("""ETA\s+([0-9:]+)""", RegexOption.IGNORE_CASE)
    private val percentRegex = Regex("""\[download]\s+([0-9]+(?:\.[0-9]+)?)%""")

    fun initializeAsync(context: Context) {
        val appContext = context.applicationContext
        appScope.launch {
            ensureInitialized(appContext)
        }
    }

    suspend fun ensureInitialized(context: Context): Result<YtDlpEngineState.Ready> =
        withContext(Dispatchers.IO) {
            val current = _engineState.value
            if (current is YtDlpEngineState.Ready) {
                return@withContext Result.success(current)
            }
            initMutex.withLock {
                val rechecked = _engineState.value
                if (rechecked is YtDlpEngineState.Ready) {
                    return@withContext Result.success(rechecked)
                }
                _engineState.value = YtDlpEngineState.Initializing
                try {
                    val appContext = context.applicationContext
                    YoutubeDL.getInstance().init(appContext)

                    ffmpegReady = runCatching {
                        FFmpeg.getInstance().init(appContext)
                        true
                    }.onFailure { err ->
                        Log.w(TAG, "FFmpeg init failed; merging/MP3 extraction may be unavailable", err)
                    }.getOrDefault(false)

                    aria2cReady = runCatching {
                        Aria2c.getInstance().init(appContext)
                        true
                    }.onFailure { err ->
                        Log.w(TAG, "Aria2c init failed; falling back to native yt-dlp downloader", err)
                    }.getOrDefault(false)

                    val ready = YtDlpEngineState.Ready(
                        ffmpegReady = ffmpegReady,
                        aria2cReady = aria2cReady
                    )
                    _engineState.value = ready
                    Result.success(ready)
                } catch (e: Throwable) {
                    val msg = e.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to initialize on-device download engine."
                    Log.e(TAG, "YoutubeDL init failed", e)
                    _engineState.value = YtDlpEngineState.Error(msg)
                    Result.failure(e)
                }
            }
        }

    suspend fun fetchMediaInfo(
        context: Context,
        url: String,
        platform: MediaPlatform
    ): Result<FetchedMediaMetadata> = withContext(Dispatchers.IO) {
        val initRes = ensureInitialized(context)
        if (initRes.isFailure) {
            return@withContext Result.failure(
                initRes.exceptionOrNull() ?: IllegalStateException("Download engine is unavailable.")
            )
        }
        try {
            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--extractor-retries", "3")
                addOption("--socket-timeout", "20")
            }
            val info = YoutubeDL.getInstance().getInfo(request)
            Result.success(mapVideoInfoToMetadata(url, platform, info))
        } catch (e: Exception) {
            Log.w(TAG, "getInfo failed for $url", e)
            Result.failure(IllegalStateException(cleanExtractorError(e.message)))
        }
    }

    internal fun mapVideoInfoToMetadata(
        url: String,
        platform: MediaPlatform,
        info: VideoInfo
    ): FetchedMediaMetadata {
        val parsedFormats = info.formats.orEmpty().map { f ->
            val rawSize = when {
                f.fileSize > 0L -> f.fileSize
                f.fileSizeApproximate > 0L -> f.fileSizeApproximate
                else -> -1L
            }
            ParsedFormatInfo(
                formatId = f.formatId.orEmpty(),
                ext = f.ext.orEmpty().lowercase(),
                vcodec = f.vcodec,
                acodec = f.acodec,
                width = f.width,
                height = f.height,
                fps = f.fps,
                fileSizeBytes = rawSize,
                abrKbps = f.abr.toInt().coerceAtLeast(0),
                tbrKbps = f.tbr.toInt().coerceAtLeast(0)
            )
        }
        val durationMs = (info.duration * 1000L).coerceAtLeast(0L)
        val options = buildQualityOptions(parsedFormats, durationMs)
        val maxHeight = options.filter { !it.isAudioOnly }.maxOfOrNull { it.height } ?: 0
        val cleanTitle = info.title?.trim().takeUnless { it.isNullOrBlank() } ?: "Untitled Media"
        return FetchedMediaMetadata(
            sourceUrl = url,
            platform = platform,
            title = cleanTitle,
            authorHandle = info.uploader?.trim()?.takeIf { it.isNotBlank() },
            thumbnailUrl = info.thumbnail?.trim()?.takeIf { it.startsWith("http") },
            durationMs = durationMs,
            maxHeight = maxHeight,
            options = options,
            isDirectFile = false
        )
    }

    internal fun buildQualityOptions(
        formats: List<ParsedFormatInfo>,
        durationMs: Long
    ): List<MediaQualityOption> {
        val hasVideo = { f: ParsedFormatInfo ->
            !f.vcodec.isNullOrBlank() && f.vcodec != "none" && f.height > 0
        }
        val hasAudio = { f: ParsedFormatInfo ->
            !f.acodec.isNullOrBlank() && f.acodec != "none"
        }

        val videoFormats = formats.filter(hasVideo)
        val audioOnlyFormats = formats.filter { hasAudio(it) && !hasVideo(it) }
        val bestAudio = audioOnlyFormats.maxWithOrNull(
            compareBy<ParsedFormatInfo>({ it.abrKbps }, { it.fileSizeBytes })
        )
        val bestAudioSize = bestAudio?.fileSizeBytes?.takeIf { it > 0L }
            ?: estimateBytesFromBitrate(bestAudio?.abrKbps ?: 128, durationMs)

        val buckets = listOf(
            2160 to "4K (2160p)",
            1440 to "2K (1440p)",
            1080 to "1080p Full HD",
            720 to "720p HD",
            480 to "480p SD",
            360 to "360p"
        )

        val maxSourceHeight = videoFormats.maxOfOrNull { it.height } ?: 0
        val videoOptions = mutableListOf<MediaQualityOption>()

        for ((targetHeight, label) in buckets) {
            if (maxSourceHeight <= 0) continue
            // Include only buckets up to the source's actual max resolution (with tiny tolerance for odd crops like 1072p)
            val matchedInBucket = videoFormats.filter { f ->
                when (targetHeight) {
                    2160 -> f.height in 1800..2400
                    1440 -> f.height in 1200..1799
                    1080 -> f.height in 900..1199
                    720 -> f.height in 600..899
                    480 -> f.height in 420..599
                    else -> f.height in 240..419
                }
            }
            if (matchedInBucket.isEmpty()) continue

            val preferredVideo = matchedInBucket.maxWithOrNull(
                compareBy<ParsedFormatInfo>(
                    { if (it.ext == "mp4") 1 else 0 },
                    { it.fps },
                    { it.tbrKbps },
                    { it.fileSizeBytes }
                )
            ) ?: continue

            val isMuxed = hasAudio(preferredVideo)
            val rawVideoBytes = preferredVideo.fileSizeBytes.takeIf { it > 0L }
                ?: estimateBytesFromBitrate(preferredVideo.tbrKbps, durationMs)
            val approxTotal = if (rawVideoBytes > 0L) {
                if (isMuxed) rawVideoBytes else rawVideoBytes + bestAudioSize.coerceAtLeast(0L)
            } else {
                -1L
            }

            val codecShort = simplifyCodec(preferredVideo.vcodec)
            val fpsLabel = if (preferredVideo.fps >= 24) "${preferredVideo.fps}fps" else ""
            val container = if (preferredVideo.ext == "webm" && !codecShort.equals("H.264", true)) "mkv" else "mp4"
            val mimeType = if (container == "mkv") "video/x-matroska" else "video/mp4"
            val details = listOfNotNull(
                container.uppercase(),
                codecShort.takeIf { it.isNotBlank() },
                fpsLabel.takeIf { it.isNotBlank() }
            ).joinToString(" · ")

            val badge = when (targetHeight) {
                2160 -> "4K"
                1440 -> "2K"
                1080 -> "FHD"
                720 -> "HD"
                else -> "${targetHeight}p"
            }

            val selector = "bestvideo[height<=$targetHeight]+bestaudio/best[height<=$targetHeight]/best"
            videoOptions += MediaQualityOption(
                id = "video_${targetHeight}",
                label = label,
                subLabel = details,
                qualityBadge = badge,
                formatSelector = selector,
                outputContainer = container,
                mimeType = mimeType,
                approxSizeBytes = approxTotal,
                height = preferredVideo.height,
                fps = preferredVideo.fps,
                codecLabel = codecShort,
                isAudioOnly = false
            )
        }

        // Fallback if a platform returns video formats with non-standard heights (e.g. vertical Shorts < 240 or unknown height)
        if (videoOptions.isEmpty() && formats.isNotEmpty()) {
            val best = videoFormats.maxByOrNull { it.tbrKbps }
            val approx = best?.fileSizeBytes?.takeIf { it > 0L } ?: -1L
            videoOptions += MediaQualityOption(
                id = "video_best",
                label = if (maxSourceHeight > 0) "Best Quality (${maxSourceHeight}p)" else "Best Available Quality",
                subLabel = "MP4 · Auto merged audio",
                qualityBadge = if (maxSourceHeight >= 720) "HD" else "MP4",
                formatSelector = "bestvideo+bestaudio/best",
                outputContainer = "mp4",
                mimeType = "video/mp4",
                approxSizeBytes = approx,
                height = maxSourceHeight,
                fps = best?.fps ?: 0,
                codecLabel = simplifyCodec(best?.vcodec),
                isAudioOnly = false
            )
        }

        val audioOptions = mutableListOf<MediaQualityOption>()
        // MP3 options (converted via FFmpeg --extract-audio)
        listOf(320, 192, 128).forEach { bitrate ->
            audioOptions += MediaQualityOption(
                id = "audio_mp3_$bitrate",
                label = "MP3 · ${bitrate} kbps",
                subLabel = "Converted audio (FFmpeg)",
                qualityBadge = "MP3",
                formatSelector = "bestaudio/best",
                outputContainer = "mp3",
                mimeType = "audio/mpeg",
                approxSizeBytes = estimateBytesFromBitrate(bitrate, durationMs),
                isAudioOnly = true,
                audioBitrateKbps = bitrate
            )
        }

        // Original M4A/Opus audio stream if available
        if (bestAudio != null) {
            val origExt = when {
                bestAudio.ext.contains("m4a") || bestAudio.acodec?.startsWith("mp4a") == true -> "m4a"
                bestAudio.ext.contains("opus") || bestAudio.acodec?.contains("opus") == true -> "opus"
                else -> bestAudio.ext.ifBlank { "m4a" }
            }
            val origMime = when (origExt) {
                "opus" -> "audio/ogg"
                "webm" -> "audio/webm"
                else -> "audio/mp4"
            }
            val abrText = if (bestAudio.abrKbps > 0) "${bestAudio.abrKbps} kbps · " else ""
            audioOptions += MediaQualityOption(
                id = "audio_orig_$origExt",
                label = "Original Audio (${origExt.uppercase()})",
                subLabel = "${abrText}No re-encoding",
                qualityBadge = origExt.uppercase(),
                formatSelector = if (bestAudio.formatId.isNotBlank()) bestAudio.formatId else "bestaudio/best",
                outputContainer = origExt,
                mimeType = origMime,
                approxSizeBytes = bestAudioSize,
                isAudioOnly = true,
                audioBitrateKbps = bestAudio.abrKbps
            )
        }

        return videoOptions + audioOptions
    }

    fun buildDownloadRequest(
        url: String,
        outputDir: File,
        fileStem: String,
        formatSelector: String,
        outputContainer: String,
        isAudioOnly: Boolean,
        audioBitrateKbps: Int,
        useAria2c: Boolean = aria2cReady
    ): YoutubeDLRequest {
        val outputTemplate = File(outputDir, "$fileStem.%(ext)s").absolutePath
        return YoutubeDLRequest(url).apply {
            addOption("--continue")
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--retries", "10")
            addOption("--fragment-retries", "10")
            addOption("--extractor-retries", "3")
            addOption("--file-access-retries", "3")
            addOption("--retry-sleep", "http:exp=1:20")
            addOption("--retry-sleep", "fragment:exp=1:20")
            addOption("--concurrent-fragments", "4")
            addOption("--newline")
            addOption("-o", outputTemplate)

            if (useAria2c) {
                addOption("--downloader", "http,https,ftp,ftps:libaria2c.so")
                addOption(
                    "--downloader-args",
                    "aria2c:--file-allocation=none --max-tries=5 --retry-wait=2 --console-log-level=warn -x 4 -s 4 -k 1M"
                )
            }

            if (isAudioOnly) {
                addOption("-f", formatSelector.ifBlank { "bestaudio/best" })
                if (outputContainer.equals("mp3", ignoreCase = true)) {
                    addOption("--extract-audio")
                    addOption("--audio-format", "mp3")
                    val qualityArg = if (audioBitrateKbps > 0) "${audioBitrateKbps}K" else "192K"
                    addOption("--audio-quality", qualityArg)
                }
            } else {
                addOption("-f", formatSelector.ifBlank { "bestvideo+bestaudio/best" })
                val mergeFormat = if (outputContainer.equals("mkv", ignoreCase = true)) "mkv" else "mp4"
                addOption("--merge-output-format", mergeFormat)
            }
        }
    }

    suspend fun executeDownload(
        context: Context,
        processId: String,
        request: YoutubeDLRequest,
        onProgress: (YtDlpProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val initRes = ensureInitialized(context)
        if (initRes.isFailure) {
            return@withContext Result.failure(
                initRes.exceptionOrNull() ?: IllegalStateException("Download engine unavailable.")
            )
        }
        try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                val parsed = parseProgressLine(progress, etaInSeconds, line)
                onProgress(parsed)
            }
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    internal fun parseProgressLine(
        callbackProgress: Float,
        etaInSeconds: Long,
        line: String
    ): YtDlpProgress {
        val lower = line.lowercase()
        val isMerging = lower.contains("[merger]") ||
            lower.contains("[extractaudio]") ||
            lower.contains("[ffmpeg]") ||
            lower.contains("merging formats")

        val regexPct = percentRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val rawPct = when {
            callbackProgress >= 0f -> callbackProgress
            regexPct != null -> regexPct
            else -> -1f
        }
        val clampedPct = if (rawPct >= 0f && !rawPct.isNaN()) {
            rawPct.toInt().coerceIn(0, 100)
        } else {
            -1
        }

        val speed = speedRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
        val eta = when {
            etaInSeconds > 0L -> formatEtaSeconds(etaInSeconds)
            else -> etaRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
        }

        return YtDlpProgress(
            percent = if (isMerging && clampedPct < 0) 99 else clampedPct,
            speedText = if (isMerging) "Processing" else speed,
            etaText = if (isMerging) "" else eta,
            isMerging = isMerging
        )
    }

    suspend fun updateExtractor(
        context: Context,
        channel: ExtractorChannel
    ): Result<String> = withContext(Dispatchers.IO) {
        val initRes = ensureInitialized(context)
        if (initRes.isFailure) {
            return@withContext Result.failure(
                initRes.exceptionOrNull() ?: IllegalStateException("Engine failed to initialize.")
            )
        }
        try {
            val ytChannel = when (channel) {
                ExtractorChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
                ExtractorChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
            }
            val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, ytChannel)
            val msg = when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Extractor updated (${channel.label} channel)."
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Extractor is already up to date (${channel.label})."
                else -> "Update check completed (${channel.label})."
            }
            Result.success(msg)
        } catch (e: Throwable) {
            Log.e(TAG, "updateYoutubeDL failed", e)
            Result.failure(
                IllegalStateException(
                    e.message?.takeIf { it.isNotBlank() } ?: "Failed to update extractor engine."
                )
            )
        }
    }

    fun cancelProcess(processId: String): Boolean {
        return runCatching {
            YoutubeDL.getInstance().destroyProcessById(processId)
        }.getOrDefault(false)
    }

    internal fun formatEtaSeconds(seconds: Long): String {
        if (seconds <= 0L) return ""
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        return if (h > 0) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%02d:%02d".format(m, s)
        }
    }

    private fun estimateBytesFromBitrate(kbps: Int, durationMs: Long): Long {
        if (kbps <= 0 || durationMs <= 0L) return -1L
        val seconds = durationMs / 1000.0
        return (kbps * 1000.0 / 8.0 * seconds).toLong()
    }

    private fun simplifyCodec(codec: String?): String {
        val c = codec?.lowercase().orEmpty()
        return when {
            c.startsWith("avc1") || c.contains("h264") -> "H.264"
            c.startsWith("hev1") || c.startsWith("hvc1") || c.contains("h265") -> "H.265"
            c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
            c.startsWith("av01") || c.contains("av1") -> "AV1"
            c.startsWith("mp4a") -> "AAC"
            c.contains("opus") -> "Opus"
            else -> ""
        }
    }

    private fun cleanExtractorError(raw: String?): String {
        val text = raw.orEmpty().trim()
        if (text.isBlank()) return "Could not inspect this link. Check the URL and internet connection."
        val errLine = text.lineSequence()
            .firstOrNull { it.contains("ERROR:", ignoreCase = true) }
            ?.substringAfter("ERROR:", "")
            ?.trim()
            ?: text.lineSequence().lastOrNull { it.isNotBlank() }
            ?: text
        return when {
            errLine.contains("private", ignoreCase = true) || errLine.contains("login", ignoreCase = true) ->
                "This media appears private or requires login."
            errLine.contains("unsupported url", ignoreCase = true) ->
                "This URL is not supported by the extractor yet. Try updating the extractor in Settings."
            errLine.contains("unable to resolve host", ignoreCase = true) ||
                errLine.contains("network", ignoreCase = true) ->
                "Network error. Check your connection and try again."
            else -> errLine.take(180)
        }
    }
}
