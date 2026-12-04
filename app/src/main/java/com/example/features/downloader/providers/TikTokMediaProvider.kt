package com.example.features.downloader.providers

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object TikTokMediaProvider : MediaProvider {

    override val platform: MediaPlatform = MediaPlatform.TIKTOK

    override fun matches(host: String): Boolean {
        val h = host.lowercase()
        return h == "tiktok.com" || h.endsWith(".tiktok.com") || h.endsWith(".tiktokv.com")
    }

    internal data class ParsedTikTokMedia(
        val title: String? = null,
        val coverUrl: String? = null,
        val authorHandle: String? = null,
        val durationMs: Long = -1L,
        val hdVideoUrl: String? = null,
        val fullQualityUrl: String? = null,
        val standardMp4Urls: List<String> = emptyList(),
        val resolutionVariants: List<Pair<String, String>> = emptyList(),
        val directAudioUrl: String? = null,
        val hdSizeBytes: Long = -1L,
        val standardSizeBytes: Long = -1L
    ) {
        val allVideoUrls: List<String>
            get() = buildList {
                hdVideoUrl?.let(::add)
                fullQualityUrl?.let(::add)
                addAll(standardMp4Urls)
                resolutionVariants.forEach { add(it.second) }
            }.map(MediaParsingUtils::ensureHttpsUrl)
                .filter { it.startsWith("https://", ignoreCase = true) }
                .distinct()
    }

    override suspend fun resolve(
        client: OkHttpClient,
        cookieJar: CookieJar,
        normalizedUrl: String
    ): Result<ResolvedMediaResult> = withContext(Dispatchers.IO) {
        try {
            var canonicalUrl = normalizedUrl
            var htmlParsed = ParsedTikTokMedia()

            // Step 1: Fetch TikTok page to follow vt.tiktok.com / vm.tiktok.com redirects & gather cookies
            runCatching {
                val pageReq = Request.Builder()
                    .url(normalizedUrl)
                    .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", "https://www.tiktok.com/")
                    .get()
                    .build()

                client.newCall(pageReq).execute().use { resp ->
                    canonicalUrl = MediaParsingUtils.ensureHttpsUrl(resp.request.url.toString())
                    val ct = resp.header("Content-Type").orEmpty().substringBefore(";").trim()
                    if (ct.startsWith("video/", ignoreCase = true)) {
                        val size = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        val directParsed = ParsedTikTokMedia(
                            title = Uri.parse(canonicalUrl).lastPathSegment ?: "TikTok Video",
                            hdVideoUrl = canonicalUrl,
                            fullQualityUrl = canonicalUrl,
                            standardMp4Urls = listOf(canonicalUrl),
                            hdSizeBytes = size,
                            standardSizeBytes = size
                        )
                        return@withContext Result.success(
                            ResolvedMediaResult(
                                platform = MediaPlatform.TIKTOK,
                                sourceUrl = canonicalUrl,
                                title = directParsed.title ?: "TikTok Video",
                                options = buildOptionsFromMedia(directParsed),
                                refererUrl = "https://www.tiktok.com/",
                                sessionCookieJar = cookieJar
                            )
                        )
                    }
                    if (resp.isSuccessful) {
                        val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                        htmlParsed = parseTikTokHtml(html)
                    }
                }
            }

            // Step 2: Query TikTok oEmbed when title or cover is missing
            var oembedTitle: String? = null
            var oembedCover: String? = null
            var oembedAuthor: String? = null
            if (htmlParsed.title.isNullOrBlank() || htmlParsed.coverUrl.isNullOrBlank()) {
                runCatching {
                    val encoded = URLEncoder.encode(canonicalUrl, "UTF-8")
                    val req = Request.Builder()
                        .url("https://www.tiktok.com/oembed?url=$encoded")
                        .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val json = JSONObject(resp.body?.string().orEmpty())
                            oembedTitle = json.optString("title").takeIf { it.isNotBlank() }
                            oembedCover = json.optString("thumbnail_url").takeIf { it.isNotBlank() }
                                ?.let(MediaParsingUtils::ensureHttpsUrl)
                            oembedAuthor = json.optString("author_unique_id").takeIf { it.isNotBlank() }
                                ?: json.optString("author_name").takeIf { it.isNotBlank() }
                        }
                    }
                }
            }

            // Step 3: Always query TikWM JSON API when HD stream, video stream, or direct MP3 is missing
            val apiParsed = if (
                htmlParsed.hdVideoUrl.isNullOrBlank() ||
                htmlParsed.allVideoUrls.isEmpty() ||
                htmlParsed.directAudioUrl.isNullOrBlank()
            ) {
                fetchFromTikWmApi(client, canonicalUrl)
                    ?: if (canonicalUrl != normalizedUrl) fetchFromTikWmApi(client, normalizedUrl) else null
            } else {
                null
            }

            val merged = mergeParsedMedia(htmlParsed, apiParsed, oembedTitle, oembedCover, oembedAuthor)
            val options = buildOptionsFromMedia(merged)

            if (options.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Unable to find a downloadable stream for this TikTok link. Check that the video is public."
                    )
                )
            }

            val finalTitle = merged.title
                ?.takeIf { it.isNotBlank() && !it.equals("TikTok", ignoreCase = true) }
                ?: merged.authorHandle?.let { "TikTok video by @$it" }
                ?: "TikTok Video"

            Result.success(
                ResolvedMediaResult(
                    platform = MediaPlatform.TIKTOK,
                    sourceUrl = canonicalUrl,
                    title = finalTitle,
                    authorHandle = merged.authorHandle,
                    thumbnailUrl = merged.coverUrl,
                    durationMs = merged.durationMs,
                    options = options,
                    refererUrl = "https://www.tiktok.com/",
                    sessionCookieJar = cookieJar
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun mergeParsedMedia(
        html: ParsedTikTokMedia,
        api: ParsedTikTokMedia?,
        oembedTitle: String?,
        oembedCover: String?,
        oembedAuthor: String?
    ): ParsedTikTokMedia {
        return ParsedTikTokMedia(
            title = api?.title ?: html.title ?: oembedTitle,
            coverUrl = api?.coverUrl ?: html.coverUrl ?: oembedCover,
            authorHandle = html.authorHandle ?: api?.authorHandle ?: oembedAuthor,
            durationMs = if ((api?.durationMs ?: -1L) > 0L) api!!.durationMs else html.durationMs,
            hdVideoUrl = api?.hdVideoUrl ?: html.hdVideoUrl,
            fullQualityUrl = api?.fullQualityUrl ?: html.fullQualityUrl,
            standardMp4Urls = (api?.standardMp4Urls.orEmpty() + html.standardMp4Urls).distinct(),
            resolutionVariants = (html.resolutionVariants + api?.resolutionVariants.orEmpty()).distinctBy { it.second },
            directAudioUrl = api?.directAudioUrl ?: html.directAudioUrl,
            hdSizeBytes = api?.hdSizeBytes?.takeIf { it > 0L } ?: html.hdSizeBytes,
            standardSizeBytes = api?.standardSizeBytes?.takeIf { it > 0L } ?: html.standardSizeBytes
        )
    }

    internal fun buildOptionsFromMedia(media: ParsedTikTokMedia): List<MediaFormatOption> {
        val options = mutableListOf<MediaFormatOption>()
        val allVideo = media.allVideoUrls

        val explicitHdUrl = media.hdVideoUrl?.let(MediaParsingUtils::ensureHttpsUrl)
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: media.resolutionVariants.firstOrNull { it.first.contains("1080") }?.second
                ?.let(MediaParsingUtils::ensureHttpsUrl)
                ?.takeIf { it.startsWith("https://", ignoreCase = true) }

        val standardUrl = media.fullQualityUrl?.let(MediaParsingUtils::ensureHttpsUrl)
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: media.standardMp4Urls.firstOrNull()?.let(MediaParsingUtils::ensureHttpsUrl)
                ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: allVideo.lastOrNull()

        if (allVideo.isNotEmpty()) {
            val primaryHd = explicitHdUrl ?: allVideo.first()
            options.add(
                MediaFormatOption(
                    id = "tiktok_hd",
                    type = DownloadOptionType.HD_DOWNLOAD,
                    label = DownloadOptionType.HD_DOWNLOAD.label,
                    qualityBadge = if (explicitHdUrl != null) "High Bitrate HD" else "Best Available HD",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = (listOf(primaryHd) + allVideo).distinct(),
                    fileSizeBytes = media.hdSizeBytes.takeIf { it > 0L } ?: media.standardSizeBytes
                )
            )

            val mp4Candidates = buildList {
                if (standardUrl != null && standardUrl != primaryHd) add(standardUrl)
                allVideo.filter { it != primaryHd }.forEach(::add)
                add(primaryHd)
            }.distinct()

            val mp4Size = if (standardUrl != null && standardUrl != primaryHd && media.standardSizeBytes > 0L) {
                media.standardSizeBytes
            } else {
                media.standardSizeBytes.takeIf { it > 0L } ?: media.hdSizeBytes
            }

            options.add(
                MediaFormatOption(
                    id = "tiktok_mp4",
                    type = DownloadOptionType.MP4,
                    label = DownloadOptionType.MP4.label,
                    qualityBadge = "Standard MP4",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = mp4Candidates,
                    fileSizeBytes = mp4Size
                )
            )
        }

        // Just MP3 option: prefer direct audio URL and always include video extraction fallback
        val audioUrl = media.directAudioUrl?.let(MediaParsingUtils::ensureHttpsUrl)
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
        if (audioUrl != null) {
            options.add(
                MediaFormatOption(
                    id = "tiktok_just_mp3_direct",
                    type = DownloadOptionType.JUST_MP3,
                    label = DownloadOptionType.JUST_MP3.label,
                    qualityBadge = "Direct MP3",
                    mimeType = "audio/mpeg",
                    extension = "mp3",
                    candidateUrls = listOf(audioUrl),
                    isAudioOnly = true,
                    requiresAudioExtraction = false,
                    fallbackExtractionUrls = allVideo
                )
            )
        } else if (allVideo.isNotEmpty()) {
            options.add(
                MediaFormatOption(
                    id = "tiktok_just_mp3_extract",
                    type = DownloadOptionType.JUST_MP3,
                    label = DownloadOptionType.JUST_MP3.label,
                    qualityBadge = "Audio Track",
                    mimeType = "audio/mp4",
                    extension = "m4a",
                    candidateUrls = allVideo,
                    isAudioOnly = true,
                    requiresAudioExtraction = true
                )
            )
        }

        return options
    }

    internal fun parseTikTokHtml(html: String): ParsedTikTokMedia {
        if (html.isBlank()) return ParsedTikTokMedia()

        val urls = mutableListOf<String>()
        val variants = mutableListOf<Pair<String, String>>()
        var title: String? = MediaParsingUtils.extractMetaContent(html, "og:title")
        var cover: String? = MediaParsingUtils.extractMetaContent(html, "og:image")
        var author: String? = null
        var size = -1L
        var durationMs = -1L
        var directAudio: String? = null

        MediaParsingUtils.extractMetaContent(html, "og:video:secure_url")?.let {
            urls.add(MediaParsingUtils.ensureHttpsUrl(it))
        }
        MediaParsingUtils.extractMetaContent(html, "og:video")?.let {
            urls.add(MediaParsingUtils.ensureHttpsUrl(it))
        }

        val universalJsonText = MediaParsingUtils.extractScriptJsonById(html, "__UNIVERSAL_DATA_FOR_REHYDRATION__")
        if (!universalJsonText.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(universalJsonText)
                val defaultScope = root.optJSONObject("__DEFAULT_SCOPE__")
                val detail = defaultScope?.optJSONObject("webapp.video-detail")
                val itemStruct = detail?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
                    ?: MediaParsingUtils.findJsonObjectWithKey(root, "video")
                if (itemStruct != null) {
                    itemStruct.optString("desc").takeIf { it.isNotBlank() }?.let { title = it }
                    itemStruct.optJSONObject("author")?.optString("uniqueId")
                        ?.takeIf { it.isNotBlank() }?.let { author = it }
                    itemStruct.optJSONObject("music")?.optString("playUrl")
                        ?.takeIf { it.isNotBlank() }?.let { directAudio = MediaParsingUtils.ensureHttpsUrl(it) }

                    val videoObj = itemStruct.optJSONObject("video")
                    if (videoObj != null) {
                        val extracted = extractUrlsFromTikTokVideoObject(videoObj)
                        urls.addAll(extracted.urls)
                        variants.addAll(extracted.variants)
                        if (cover.isNullOrBlank()) cover = extracted.coverUrl
                        if (size <= 0L) size = extracted.sizeBytes
                        if (durationMs <= 0L) durationMs = extracted.durationMs
                    }
                }
            }
        }

        if (urls.isEmpty()) {
            val sigiJsonText = MediaParsingUtils.extractScriptJsonById(html, "SIGI_STATE")
            if (!sigiJsonText.isNullOrBlank()) {
                runCatching {
                    val root = JSONObject(sigiJsonText)
                    val itemModule = root.optJSONObject("ItemModule")
                    val firstKey = itemModule?.keys()?.asSequence()?.firstOrNull()
                    val item = if (firstKey != null) itemModule.optJSONObject(firstKey) else null
                    if (item != null) {
                        item.optString("desc").takeIf { it.isNotBlank() }?.let { title = it }
                        item.optString("author").takeIf { it.isNotBlank() }?.let { author = it }
                        item.optJSONObject("music")?.optString("playUrl")
                            ?.takeIf { it.isNotBlank() }?.let { directAudio = MediaParsingUtils.ensureHttpsUrl(it) }
                        item.optJSONObject("video")?.let { videoObj ->
                            val extracted = extractUrlsFromTikTokVideoObject(videoObj)
                            urls.addAll(extracted.urls)
                            variants.addAll(extracted.variants)
                            if (cover.isNullOrBlank()) cover = extracted.coverUrl
                            if (size <= 0L) size = extracted.sizeBytes
                            if (durationMs <= 0L) durationMs = extracted.durationMs
                        }
                    }
                }
            }
        }

        val cleanUrls = urls
            .map(MediaParsingUtils::ensureHttpsUrl)
            .filter { it.startsWith("https://", ignoreCase = true) }
            .distinct()

        val hdFromVariants = variants
            .firstOrNull { it.first.contains("1080") || it.first.contains("720") }
            ?.second
            ?.let(MediaParsingUtils::ensureHttpsUrl)
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }

        return ParsedTikTokMedia(
            title = title,
            coverUrl = cover?.let(MediaParsingUtils::ensureHttpsUrl),
            authorHandle = author,
            durationMs = durationMs,
            hdVideoUrl = hdFromVariants,
            fullQualityUrl = cleanUrls.firstOrNull(),
            standardMp4Urls = cleanUrls.drop(1),
            resolutionVariants = variants.distinctBy { it.second },
            directAudioUrl = directAudio,
            standardSizeBytes = size
        )
    }

    internal fun parseTikWmApiJson(rawJson: String): ParsedTikTokMedia? {
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.optInt("code", -1) != 0) return null
            val data = root.optJSONObject("data") ?: return null

            val hdPlay = normalizeTikWmUrl(data.optString("hdplay"))
            val play = normalizeTikWmUrl(data.optString("play"))
            val wmPlay = normalizeTikWmUrl(data.optString("wmplay"))
            val music = normalizeTikWmUrl(
                data.optString("music").takeIf { it.isNotBlank() }
                    ?: data.optJSONObject("music_info")?.optString("play").orEmpty()
            )

            if (hdPlay == null && play == null && wmPlay == null && music == null) return null

            val title = data.optString("title").takeIf { it.isNotBlank() }
            val cover = normalizeTikWmUrl(
                data.optString("origin_cover").takeIf { it.isNotBlank() }
                    ?: data.optString("cover")
            )
            val author = data.optJSONObject("author")?.optString("unique_id")?.takeIf { it.isNotBlank() }
            val durationSec = data.optLong("duration", -1L)
            val durationMs = if (durationSec > 0L) durationSec * 1000L else -1L
            val hdSize = data.optLong("hd_size", -1L)
            val stdSize = data.optLong("size", -1L)

            ParsedTikTokMedia(
                title = title,
                coverUrl = cover,
                authorHandle = author,
                durationMs = durationMs,
                hdVideoUrl = hdPlay,
                fullQualityUrl = play,
                standardMp4Urls = listOfNotNull(wmPlay),
                directAudioUrl = music,
                hdSizeBytes = hdSize,
                standardSizeBytes = stdSize
            )
        }.getOrNull()
    }

    private fun normalizeTikWmUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val full = if (trimmed.startsWith("/")) "https://www.tikwm.com$trimmed" else trimmed
        return MediaParsingUtils.ensureHttpsUrl(full)
            .takeIf { it.startsWith("https://", ignoreCase = true) }
    }

    private fun fetchFromTikWmApi(client: OkHttpClient, targetUrl: String): ParsedTikTokMedia? {
        // Attempt GET first, then POST FormBody as fallback
        val getAttempt = runCatching {
            val encoded = URLEncoder.encode(targetUrl, "UTF-8")
            val req = Request.Builder()
                .url("https://www.tikwm.com/api/?url=$encoded&hd=1")
                .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) parseTikWmApiJson(resp.body?.string().orEmpty()) else null
            }
        }.getOrNull()
        if (getAttempt != null) return getAttempt

        return runCatching {
            val formBody = FormBody.Builder()
                .add("url", targetUrl)
                .add("hd", "1")
                .build()
            val req = Request.Builder()
                .url("https://www.tikwm.com/api/")
                .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                .header("Accept", "application/json")
                .post(formBody)
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) parseTikWmApiJson(resp.body?.string().orEmpty()) else null
            }
        }.getOrNull()
    }

    private data class ExtractedVideoFields(
        val urls: List<String>,
        val variants: List<Pair<String, String>>,
        val coverUrl: String?,
        val sizeBytes: Long,
        val durationMs: Long
    )

    private fun extractUrlsFromTikTokVideoObject(videoObj: JSONObject): ExtractedVideoFields {
        val urls = mutableListOf<String>()
        val variants = mutableListOf<Pair<String, String>>()

        videoObj.optString("playAddr").takeIf { it.isNotBlank() }?.let { urls.add(it) }
        videoObj.optString("downloadAddr").takeIf { it.isNotBlank() }?.let { urls.add(it) }

        val bitrateInfo: JSONArray? = videoObj.optJSONArray("bitrateInfo")
        if (bitrateInfo != null) {
            for (i in 0 until bitrateInfo.length()) {
                val entry = bitrateInfo.optJSONObject(i) ?: continue
                val gear = entry.optString("GearName").takeIf { it.isNotBlank() }
                    ?: entry.optString("gearName").takeIf { it.isNotBlank() }
                val playAddr = entry.optJSONObject("PlayAddr") ?: entry.optJSONObject("playAddr")
                val urlList = playAddr?.optJSONArray("UrlList") ?: playAddr?.optJSONArray("urlList")
                val firstUrl = urlList?.optString(0)?.takeIf { it.isNotBlank() }
                    ?.let(MediaParsingUtils::ensureHttpsUrl)
                if (firstUrl != null) {
                    urls.add(firstUrl)
                    val label = when {
                        gear?.contains("1080") == true -> "1080p"
                        gear?.contains("720") == true -> "720p"
                        gear?.contains("540") == true -> "540p"
                        else -> "MP4"
                    }
                    variants.add(label to firstUrl)
                }
            }
        }

        val cover = videoObj.optString("originCover").takeIf { it.isNotBlank() }
            ?: videoObj.optString("cover").takeIf { it.isNotBlank() }
            ?: videoObj.optString("dynamicCover").takeIf { it.isNotBlank() }

        val size = videoObj.optLong("size", -1L)
        val durationSec = videoObj.optLong("duration", -1L)
        val durationMs = if (durationSec > 0L) durationSec * 1000L else -1L
        return ExtractedVideoFields(urls, variants, cover, size, durationMs)
    }
}
