package com.example.features.downloader

import android.net.Uri
import com.example.core.security.SecurityUtils
import com.example.features.downloader.providers.MediaPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

data class MediaQualityOption(
    val id: String,
    val label: String,
    val subtitle: String,
    val height: Int,
    val outputContainer: String,
    val formatSelector: String,
    val isAudioOnly: Boolean = false,
    val audioBitrateKbps: Int = 0,
    val isDirectFile: Boolean = false,
    val directUrl: String? = null,
    val audioUrl: String? = null,
    val approxSizeBytes: Long = -1L,
    val acceptRanges: Boolean = false,
    val needsMuxing: Boolean = false
)

data class FetchedMediaMetadata(
    val sourceUrl: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val platform: MediaPlatform,
    val options: List<MediaQualityOption>,
    val isDirectBinary: Boolean = false,
    val extractorName: String = ""
)

data class DirectProbeResult(
    val finalUrl: String,
    val fileName: String,
    val contentType: String,
    val contentLength: Long,
    val acceptRanges: Boolean
)

class RemoteExtractorClient(
    private val fastClient: OkHttpClient,
    private val serverConfigRepository: ServerConfigRepository
) {
    /**
     * Hybrid smart-router:
     * 1. Direct links (explicit binary extension OR non-social HTTPS host) bypass ALL scrapers and use instant HTTP HEAD (<1s).
     * 2. Social/video platforms (TikTok, YouTube, Instagram, Facebook, X/Twitter, etc.) query ordered remote extractor APIs
     *    with hard 5s connect / 10s read / 12s call timeouts and automatic endpoint fallback.
     */
    suspend fun fetchMediaInfo(
        rawUrl: String,
        onStatus: (String) -> Unit = {}
    ): Result<FetchedMediaMetadata> = withContext(Dispatchers.IO) {
        val safeUrl = SecurityUtils.sanitizeHttpsUrl(rawUrl.trim())
            ?: return@withContext Result.failure(
                IllegalArgumentException("Enter a valid HTTPS link.")
            )
        val platform = classifyPlatform(safeUrl)
        val host = extractHost(safeUrl)
        val isSocialHost = isKnownSocialVideoHost(host)
        val hasDirectExt = hasDirectFileExtension(safeUrl)

        // Route A: Direct file or non-social URL -> instant HEAD (fallback GET Range: bytes=0-0)
        if (hasDirectExt || !isSocialHost) {
            onStatus("Checking direct link...")
            val probe = probeDirectLink(safeUrl)
            if (probe != null) {
                val isHtml = probe.contentType.equals("text/html", ignoreCase = true) ||
                    probe.contentType.equals("application/xhtml+xml", ignoreCase = true)
                if (!isHtml) {
                    val ext = guessExtension(probe.fileName, probe.contentType, safeUrl)
                    val isAudio = probe.contentType.startsWith("audio/") || ext in AUDIO_EXTENSIONS
                    val option = MediaQualityOption(
                        id = "direct_${ext.ifBlank { "file" }}",
                        label = if (isAudio) "Direct Audio (${ext.uppercase()})" else "Direct File (${ext.uppercase()})",
                        subtitle = buildString {
                            append(probe.contentType.ifBlank { "Binary file" })
                            if (probe.acceptRanges) append(" • Multi-range resume")
                        },
                        height = 0,
                        outputContainer = ext.ifBlank { "bin" },
                        formatSelector = "direct",
                        isAudioOnly = isAudio,
                        isDirectFile = true,
                        directUrl = probe.finalUrl,
                        approxSizeBytes = probe.contentLength,
                        acceptRanges = probe.acceptRanges
                    )
                    return@withContext Result.success(
                        FetchedMediaMetadata(
                            sourceUrl = safeUrl,
                            title = probe.fileName.substringBeforeLast('.').ifBlank { "Direct Download" },
                            uploader = host.ifBlank { "Direct Server" },
                            durationSec = 0L,
                            thumbnailUrl = null,
                            platform = MediaPlatform.DIRECT,
                            options = listOf(option),
                            isDirectBinary = true,
                            extractorName = "Direct HEAD Probe"
                        )
                    )
                }
            } else if (hasDirectExt) {
                // Known direct extension whose HEAD timed out/failed -> don't spin up social scrapers
                return@withContext Result.failure(
                    IllegalStateException("Could not reach the direct file server. Check the link and retry.")
                )
            }
        }

        // Route B: Social/video link (or non-social HTML page) -> remote extractor APIs with fallback
        val endpoints = serverConfigRepository.getOrderedEndpoints()
        if (endpoints.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "No extractor server configured yet. Open Settings → Extractor Server to add your free Cloudflare Worker or self-hosted server URL."
                )
            )
        }

        var lastError: String? = null
        for ((index, endpoint) in endpoints.withIndex()) {
            try {
                onStatus(
                    if (index == 0) "Fetching formats from ${endpoint.name}..."
                    else "Switching to backup: ${endpoint.name}..."
                )
                val parsed = if (endpoint.type == "cobalt") {
                    queryCobaltEndpoint(endpoint, safeUrl, platform)
                } else {
                    queryOmnikitEndpoint(endpoint, safeUrl, platform)
                }
                if (parsed.isSuccess) {
                    return@withContext parsed
                }
                lastError = parsed.exceptionOrNull()?.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                lastError = "${endpoint.name} timed out after 10s."
            } catch (e: UnknownHostException) {
                lastError = "Cannot reach ${endpoint.name} (no internet or invalid host)."
            } catch (e: Exception) {
                lastError = "${endpoint.name}: ${e.message ?: "Request failed."}"
            }
        }

        Result.failure(
            IllegalStateException(
                lastError ?: "Could not fetch formats from any extractor endpoint. Tap Retry or configure a backup server in Settings."
            )
        )
    }

    /**
     * Fast HTTP HEAD probe with automatic fallback to GET Range: bytes=0-0 (<1s typical).
     */
    suspend fun probeDirectLink(url: String): DirectProbeResult? = withContext(Dispatchers.IO) {
        val headReq = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .build()

        runCatching {
            fastClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val mime = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                    val length = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptsRanges = resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                    val fileName = resolveFileName(
                        finalUrl = resp.request.url.toString(),
                        contentDisposition = resp.header("Content-Disposition"),
                        mimeType = mime
                    )
                    if (mime.isNotBlank() || length > 0L) {
                        return@runCatching DirectProbeResult(
                            finalUrl = resp.request.url.toString(),
                            fileName = fileName,
                            contentType = mime,
                            contentLength = length,
                            acceptRanges = acceptsRanges
                        )
                    }
                }
                null
            }
        }.getOrNull()?.let { return@withContext it }

        // Fallback: GET with Range: bytes=0-0 (handles CDNs that block HEAD)
        val rangeReq = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .header("Range", "bytes=0-0")
            .build()

        runCatching {
            fastClient.newCall(rangeReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return@use null
                val mime = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                val contentRangeTotal = resp.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.trim()
                    ?.takeIf { it != "*" }
                    ?.toLongOrNull()
                val length = contentRangeTotal ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptsRanges = resp.code == 206 ||
                    resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                val fileName = resolveFileName(
                    finalUrl = resp.request.url.toString(),
                    contentDisposition = resp.header("Content-Disposition"),
                    mimeType = mime
                )
                DirectProbeResult(
                    finalUrl = resp.request.url.toString(),
                    fileName = fileName,
                    contentType = mime,
                    contentLength = length,
                    acceptRanges = acceptsRanges
                )
            }
        }.getOrNull()
    }

    private fun queryOmnikitEndpoint(
        endpoint: ExtractorEndpoint,
        targetUrl: String,
        platform: MediaPlatform
    ): Result<FetchedMediaMetadata> {
        val payload = JSONObject().put("url", targetUrl).toString()
        val req = Request.Builder()
            .url("${endpoint.url}/extract")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        fastClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                return Result.failure(
                    IllegalStateException(
                        msg.ifBlank { "${endpoint.name} returned HTTP ${resp.code}." }
                    )
                )
            }
            return parseOmnikitExtractJson(body, targetUrl, platform, endpoint.name)
        }
    }

    private fun queryCobaltEndpoint(
        endpoint: ExtractorEndpoint,
        targetUrl: String,
        platform: MediaPlatform
    ): Result<FetchedMediaMetadata> {
        val payload = JSONObject()
            .put("url", targetUrl)
            .put("videoQuality", "max")
            .toString()
        val req = Request.Builder()
            .url(endpoint.url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        fastClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return Result.failure(IllegalStateException("${endpoint.name} returned HTTP ${resp.code}."))
            }
            return parseCobaltJson(body, targetUrl, platform, endpoint.name)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val USER_AGENT = "Omnikit/1.0.6 (Android)"

        private val DIRECT_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp",
            "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac",
            "pdf", "zip", "rar", "7z", "tar", "gz", "apk",
            "jpg", "jpeg", "png", "webp", "gif", "svg",
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "txt"
        )

        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")

        private val SOCIAL_HOST_PATTERNS = listOf(
            "tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
            "youtube.com", "youtu.be", "m.youtube.com", "music.youtube.com",
            "instagram.com", "instagr.am",
            "facebook.com", "fb.watch", "fb.com", "m.facebook.com",
            "x.com", "twitter.com", "t.co",
            "reddit.com", "redd.it", "v.redd.it",
            "vimeo.com", "dailymotion.com", "dai.ly",
            "pinterest.com", "pin.it",
            "twitch.tv", "clips.twitch.tv",
            "soundcloud.com", "bilibili.com", "b23.tv",
            "threads.net", "snapchat.com", "likee.video", "snackvideo.com"
        )

        fun isKnownSocialVideoHost(host: String): Boolean {
            val clean = host.lowercase(Locale.ROOT).removePrefix("www.")
            if (clean.isBlank()) return false
            return SOCIAL_HOST_PATTERNS.any { pattern ->
                clean == pattern || clean.endsWith(".$pattern")
            }
        }

        fun hasDirectFileExtension(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            val lastSegment = path.substringAfterLast('/', "")
            val ext = lastSegment.substringAfterLast('.', "")
            return lastSegment.contains('.') && ext in DIRECT_EXTENSIONS
        }

        fun extractHost(url: String): String {
            return runCatching { Uri.parse(url).host.orEmpty() }
                .getOrDefault("")
                .ifBlank {
                    url.substringAfter("://", "")
                        .substringBefore('/')
                        .substringBefore('?')
                        .substringBefore(':')
                }
        }

        fun classifyPlatform(url: String): MediaPlatform {
            val host = extractHost(url).lowercase(Locale.ROOT)
            return when {
                host.contains("tiktok") -> MediaPlatform.TIKTOK
                host.contains("instagram") || host.contains("instagr.am") -> MediaPlatform.INSTAGRAM
                host.contains("facebook") || host.contains("fb.watch") || host.contains("fb.com") -> MediaPlatform.FACEBOOK
                else -> MediaPlatform.DIRECT
            }
        }

        fun resolveFileName(
            finalUrl: String,
            contentDisposition: String?,
            mimeType: String
        ): String {
            if (!contentDisposition.isNullOrBlank()) {
                val utf8Match = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.groupValues?.getOrNull(1)
                if (!utf8Match.isNullOrBlank()) {
                    val decoded = runCatching { Uri.decode(utf8Match) }.getOrDefault(utf8Match)
                    if (decoded.isNotBlank()) return decoded.trim('"', ' ')
                }
                val plainMatch = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.groupValues?.getOrNull(1)
                if (!plainMatch.isNullOrBlank()) return plainMatch.trim('"', ' ')
            }
            val last = finalUrl.substringBefore('?').substringBefore('#').substringAfterLast('/', "")
            if (last.isNotBlank() && last.contains('.')) {
                return runCatching { Uri.decode(last) }.getOrDefault(last)
            }
            val ext = mimeToExtension(mimeType)
            return if (ext.isNotBlank()) "omnikit_file.$ext" else "omnikit_file"
        }

        fun guessExtension(fileName: String, mimeType: String, url: String): String {
            val fromName = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (fromName.isNotBlank() && fromName.length <= 5 && fromName in DIRECT_EXTENSIONS) return fromName
            val fromUrl = url.substringBefore('?').substringBefore('#')
                .substringAfterLast('/', "")
                .substringAfterLast('.', "")
                .lowercase(Locale.ROOT)
            if (fromUrl in DIRECT_EXTENSIONS) return fromUrl
            return mimeToExtension(mimeType).ifBlank { "mp4" }
        }

        private fun mimeToExtension(mimeType: String): String {
            return when (mimeType.lowercase(Locale.ROOT)) {
                "video/mp4" -> "mp4"
                "video/webm" -> "webm"
                "video/x-matroska" -> "mkv"
                "video/quicktime" -> "mov"
                "audio/mpeg" -> "mp3"
                "audio/mp4", "audio/x-m4a", "audio/aac" -> "m4a"
                "audio/ogg", "audio/opus" -> "opus"
                "audio/wav" -> "wav"
                "audio/flac" -> "flac"
                "application/pdf" -> "pdf"
                "application/zip" -> "zip"
                "application/vnd.android.package-archive" -> "apk"
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> ""
            }
        }

        fun parseOmnikitExtractJson(
            rawJson: String,
            sourceUrl: String,
            platform: MediaPlatform,
            extractorName: String = "Omnikit API"
        ): Result<FetchedMediaMetadata> = runCatching {
            val root = JSONObject(rawJson)
            if (root.has("error") && root.optString("error").isNotBlank() && !root.has("formats")) {
                error(root.optString("error"))
            }
            // Allow cobalt JSON returned directly from a proxy worker
            if (root.has("status") && !root.has("formats")) {
                return@runCatching parseCobaltJson(rawJson, sourceUrl, platform, extractorName).getOrThrow()
            }

            val title = root.optString("title", "").trim().ifBlank { "${platform.label} Media" }
            val uploader = root.optString("uploader", "").trim()
            val durationSec = root.optLong("durationSec", root.optLong("duration", 0L))
            val thumbnailUrl = SecurityUtils.sanitizeHttpsUrl(root.optString("thumbnail", "").trim())
            val formatsArr: JSONArray = root.optJSONArray("formats") ?: JSONArray()

            val options = buildList {
                for (i in 0 until formatsArr.length()) {
                    val f = formatsArr.optJSONObject(i) ?: continue
                    val directUrl = SecurityUtils.sanitizeHttpsUrl(
                        f.optString("url", "").ifBlank { f.optString("videoUrl", "") }.trim()
                    ) ?: continue
                    val audioUrl = SecurityUtils.sanitizeHttpsUrl(f.optString("audioUrl", "").trim())
                    val isAudio = f.optBoolean("isAudioOnly", false)
                    val height = f.optInt("height", 0)
                    val ext = f.optString("ext", f.optString("container", if (isAudio) "mp3" else "mp4"))
                        .trim().lowercase(Locale.ROOT).ifBlank { if (isAudio) "mp3" else "mp4" }
                    val approxSize = f.optLong("approxSizeBytes", f.optLong("filesize", -1L))
                    val acceptRanges = f.optBoolean("acceptRanges", true)
                    val bitrateKbps = f.optInt("bitrateKbps", f.optInt("abr", 0))
                    val needsMux = !isAudio && !audioUrl.isNullOrBlank()
                    val label = f.optString("label", "").trim().ifBlank {
                        when {
                            isAudio -> "Audio (${ext.uppercase()}${if (bitrateKbps > 0) " ${bitrateKbps}k" else ""})"
                            height >= 2160 -> "4K (${height}p)"
                            height >= 1440 -> "2K (${height}p)"
                            height > 0 -> "${height}p ${ext.uppercase()}"
                            else -> "Original (${ext.uppercase()})"
                        }
                    }
                    val subtitle = f.optString("subtitle", "").trim().ifBlank {
                        buildString {
                            append(ext.uppercase())
                            if (needsMux) append(" • Video + Audio (on-device mux)")
                            else if (isAudio && bitrateKbps > 0) append(" • ${bitrateKbps} kbps")
                            else if (!isAudio) append(" • Ready stream")
                        }
                    }
                    val id = f.optString("id", "").trim().ifBlank { "fmt_${i}_${height}_$ext" }
                    add(
                        MediaQualityOption(
                            id = id,
                            label = label,
                            subtitle = subtitle,
                            height = height,
                            outputContainer = ext,
                            formatSelector = id,
                            isAudioOnly = isAudio,
                            audioBitrateKbps = bitrateKbps,
                            isDirectFile = !needsMux,
                            directUrl = directUrl,
                            audioUrl = audioUrl,
                            approxSizeBytes = approxSize,
                            acceptRanges = acceptRanges,
                            needsMuxing = needsMux
                        )
                    )
                }
            }

            if (options.isEmpty()) {
                error("No downloadable streams were returned for this link.")
            }

            // Sort video resolutions descending (4K -> 2K -> 1080p -> 720p -> ...), audio options after
            val sortedOptions = options.sortedWith(
                compareBy<MediaQualityOption> { it.isAudioOnly }
                    .thenByDescending { it.height }
                    .thenByDescending { it.audioBitrateKbps }
            )

            FetchedMediaMetadata(
                sourceUrl = sourceUrl,
                title = title,
                uploader = uploader,
                durationSec = durationSec,
                thumbnailUrl = thumbnailUrl,
                platform = platform,
                options = sortedOptions,
                isDirectBinary = false,
                extractorName = extractorName
            )
        }

        fun parseCobaltJson(
            rawJson: String,
            sourceUrl: String,
            platform: MediaPlatform,
            extractorName: String = "Cobalt API"
        ): Result<FetchedMediaMetadata> = runCatching {
            val root = JSONObject(rawJson)
            val status = root.optString("status", "").lowercase(Locale.ROOT)
            if (status == "error") {
                val errCode = root.optJSONObject("error")?.optString("code").orEmpty()
                error(errCode.ifBlank { "Extractor reported an error for this link." })
            }
            val options = mutableListOf<MediaQualityOption>()
            val mainUrl = SecurityUtils.sanitizeHttpsUrl(root.optString("url", "").trim())
            val fileName = root.optString("filename", "").trim()
            if (mainUrl != null) {
                val ext = guessExtension(fileName, "", mainUrl)
                val isAudio = ext in AUDIO_EXTENSIONS
                options.add(
                    MediaQualityOption(
                        id = "cobalt_main",
                        label = if (isAudio) "Audio (${ext.uppercase()})" else "Best Quality (${ext.uppercase()})",
                        subtitle = if (fileName.isNotBlank()) fileName else "Direct stream",
                        height = if (isAudio) 0 else 1080,
                        outputContainer = ext,
                        formatSelector = "best",
                        isAudioOnly = isAudio,
                        isDirectFile = true,
                        directUrl = mainUrl,
                        acceptRanges = true
                    )
                )
            }
            val picker = root.optJSONArray("picker")
            if (picker != null) {
                for (i in 0 until picker.length()) {
                    val item = picker.optJSONObject(i) ?: continue
                    val itemUrl = SecurityUtils.sanitizeHttpsUrl(item.optString("url", "").trim()) ?: continue
                    val type = item.optString("type", "video").lowercase(Locale.ROOT)
                    val ext = if (type == "photo") "jpg" else if (type == "audio") "mp3" else "mp4"
                    options.add(
                        MediaQualityOption(
                            id = "cobalt_pick_$i",
                            label = "Item ${i + 1} (${ext.uppercase()})",
                            subtitle = type.replaceFirstChar { it.uppercase() },
                            height = 0,
                            outputContainer = ext,
                            formatSelector = "pick_$i",
                            isAudioOnly = type == "audio",
                            isDirectFile = true,
                            directUrl = itemUrl,
                            acceptRanges = true
                        )
                    )
                }
            }
            if (options.isEmpty()) {
                error("No media URL returned by extractor.")
            }
            FetchedMediaMetadata(
                sourceUrl = sourceUrl,
                title = fileName.substringBeforeLast('.').ifBlank { "${platform.label} Video" },
                uploader = "",
                durationSec = 0L,
                thumbnailUrl = null,
                platform = platform,
                options = options,
                isDirectBinary = false,
                extractorName = extractorName
            )
        }

        fun formatEtaSeconds(seconds: Long): String {
            if (seconds <= 0L) return ""
            val h = seconds / 3600L
            val m = (seconds % 3600L) / 60L
            val s = seconds % 60L
            return when {
                h > 0L -> "${h}h ${m}m"
                m > 0L -> "${m}m ${s}s"
                else -> "${s}s"
            }
        }
    }
}
