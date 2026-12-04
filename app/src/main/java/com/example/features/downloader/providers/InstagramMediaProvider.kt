package com.example.features.downloader.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

object InstagramMediaProvider : MediaProvider {

    override val platform: MediaPlatform = MediaPlatform.INSTAGRAM

    private const val IG_WEB_APP_ID = "936619743392459"
    private const val IG_ASBD_ID = "129477"

    private val shortcodeRegex = Regex(
        """instagram\.com/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )

    internal data class ParsedInstagramMedia(
        val title: String? = null,
        val thumbnailUrl: String? = null,
        val authorHandle: String? = null,
        val durationMs: Long = -1L,
        val hdVideoUrls: List<String> = emptyList(),
        val standardVideoUrls: List<String> = emptyList(),
        val dashVideoUrls: List<String> = emptyList(),
        val directAudioUrls: List<String> = emptyList(),
        val maxHeight: Int = 0
    ) {
        val allProgressiveUrls: List<String>
            get() = (hdVideoUrls + standardVideoUrls)
                .map(MediaParsingUtils::ensureHttpsUrl)
                .filter(MediaParsingUtils::isPlayableMediaCandidateUrl)
                .distinct()

        val allVideoUrls: List<String>
            get() = (allProgressiveUrls + dashVideoUrls)
                .map(MediaParsingUtils::ensureHttpsUrl)
                .filter(MediaParsingUtils::isPlayableMediaCandidateUrl)
                .distinct()
    }

    override fun matches(host: String): Boolean {
        val h = host.lowercase()
        return h == "instagram.com" || h.endsWith(".instagram.com") || h == "instagr.am"
    }

    override suspend fun resolve(
        client: OkHttpClient,
        cookieJar: CookieJar,
        normalizedUrl: String
    ): Result<ResolvedMediaResult> = withContext(Dispatchers.IO) {
        try {
            var canonicalUrl = normalizeInstagramUrl(normalizedUrl)
            var merged = ParsedInstagramMedia()

            // Strategy 1: Fetch page (resolves /share/ & instagr.am redirects + collects csrftoken cookies)
            runCatching {
                val req = Request.Builder()
                    .url(canonicalUrl)
                    .header("User-Agent", MediaParsingUtils.DESKTOP_BROWSER_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .get()
                    .build()

                client.newCall(req).execute().use { resp ->
                    val redirected = MediaParsingUtils.ensureHttpsUrl(resp.request.url.toString())
                    if (!redirected.contains("/accounts/login", ignoreCase = true)) {
                        canonicalUrl = normalizeInstagramUrl(redirected)
                    }
                    if (resp.isSuccessful) {
                        val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                        merged = mergeInstagram(merged, extractFromHtml(html))
                    }
                }
            }

            val shortcode = extractShortcode(canonicalUrl) ?: extractShortcode(normalizedUrl)

            // Strategy 2: Public Embed Captioned Page (/reel/{code}/embed/captioned/)
            if (merged.allProgressiveUrls.isEmpty() && shortcode != null) {
                val embedUrls = listOf(
                    "https://www.instagram.com/reel/$shortcode/embed/captioned/",
                    "https://www.instagram.com/p/$shortcode/embed/captioned/"
                )
                for (embedUrl in embedUrls) {
                    if (merged.allProgressiveUrls.isNotEmpty()) break
                    runCatching {
                        val req = Request.Builder()
                            .url(embedUrl)
                            .header("User-Agent", MediaParsingUtils.DESKTOP_BROWSER_UA)
                            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                            .header("Accept-Language", "en-US,en;q=0.9")
                            .header("Referer", "https://www.instagram.com/")
                            .get()
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                                merged = mergeInstagram(merged, extractFromHtml(html))
                            }
                        }
                    }
                }
            }

            // Strategy 3: Instagram Web GraphQL & JSON Info Endpoints
            if (merged.allProgressiveUrls.isEmpty() && shortcode != null) {
                val csrf = (cookieJar as? InMemorySessionCookieJar)
                    ?.getCookieValue("instagram.com", "csrftoken")
                    ?: "omnikit"
                val gqlResult = fetchInstagramGraphQl(client, shortcode, csrf)
                if (gqlResult != null) {
                    merged = mergeInstagram(merged, gqlResult)
                }
            }

            // Strategy 4: ?__a=1&__d=dis public JSON endpoint
            if (merged.allProgressiveUrls.isEmpty() && shortcode != null) {
                runCatching {
                    val req = Request.Builder()
                        .url("https://www.instagram.com/p/$shortcode/?__a=1&__d=dis")
                        .header("User-Agent", MediaParsingUtils.DESKTOP_BROWSER_UA)
                        .header("X-IG-App-ID", IG_WEB_APP_ID)
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            parseInstagramJsonPayload(body)?.let {
                                merged = mergeInstagram(merged, it)
                            }
                        }
                    }
                }
            }

            // Strategy 5: Link-preview crawler UA fallback (for public og:video SSR tags)
            if (merged.allProgressiveUrls.isEmpty()) {
                val targetUrl = shortcode?.let { "https://www.instagram.com/reel/$it/" } ?: canonicalUrl
                runCatching {
                    val req = Request.Builder()
                        .url(targetUrl)
                        .header("User-Agent", MediaParsingUtils.META_CRAWLER_UA)
                        .header("Accept", "text/html")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                            merged = mergeInstagram(merged, extractFromHtml(html))
                        }
                    }
                }
            }

            val options = buildOptionsFromMedia(merged)
            if (options.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "Unable to extract a public stream for this Instagram Reel. Ensure the post is public and not login-restricted."
                    )
                )
            }

            val finalTitle = merged.title
                ?.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }
                ?: merged.authorHandle?.let { "Instagram Reel by @$it" }
                ?: "Instagram Reel"

            Result.success(
                ResolvedMediaResult(
                    platform = MediaPlatform.INSTAGRAM,
                    sourceUrl = canonicalUrl,
                    title = finalTitle,
                    authorHandle = merged.authorHandle,
                    thumbnailUrl = merged.thumbnailUrl,
                    durationMs = merged.durationMs,
                    options = options,
                    refererUrl = "https://www.instagram.com/",
                    sessionCookieJar = cookieJar,
                    userAgentOverride = MediaParsingUtils.DESKTOP_BROWSER_UA
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun parseInstagramHtml(
        html: String,
        sourceUrl: String,
        cookieJar: CookieJar? = null
    ): ResolvedMediaResult? {
        val parsed = extractFromHtml(html)
        val options = buildOptionsFromMedia(parsed)
        if (options.isEmpty()) return null
        val finalTitle = parsed.title
            ?.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }
            ?: "Instagram Reel"
        return ResolvedMediaResult(
            platform = MediaPlatform.INSTAGRAM,
            sourceUrl = sourceUrl,
            title = finalTitle,
            authorHandle = parsed.authorHandle,
            thumbnailUrl = parsed.thumbnailUrl,
            durationMs = parsed.durationMs,
            options = options,
            refererUrl = "https://www.instagram.com/",
            sessionCookieJar = cookieJar
        )
    }

    internal fun extractFromHtml(html: String): ParsedInstagramMedia {
        if (html.isBlank()) return ParsedInstagramMedia()

        val versionStreams = extractVideoVersionsFromText(html)
        val genericVideoUrls = MediaParsingUtils.extractVideoUrlsFromHtml(
            html,
            listOf("video_url", "contentUrl", "playable_url", "playable_url_quality_hd")
        )
        val dash = MediaParsingUtils.extractDashMediaStreams(html)

        val hdUrls = buildList {
            if (versionStreams.isNotEmpty()) add(versionStreams.first().second)
            addAll(
                MediaParsingUtils.extractVideoUrlsFromHtml(html, listOf("playable_url_quality_hd"))
            )
        }.distinct()

        val stdUrls = buildList {
            if (versionStreams.size > 1) add(versionStreams.last().second)
            addAll(genericVideoUrls)
        }.distinct()

        val rawTitle = MediaParsingUtils.extractMetaContent(html, "og:title")
            ?: MediaParsingUtils.extractMetaContent(html, "twitter:title")
            ?: MediaParsingUtils.extractTitleTag(html)
        val cleanTitle = rawTitle
            ?.removeSuffix("• Instagram photos and videos")
            ?.removeSuffix("| Instagram")
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) && !it.startsWith("Login") }

        val cover = MediaParsingUtils.extractMetaContent(html, "og:image")
            ?.let(MediaParsingUtils::ensureHttpsUrl)
        val authorMatch = Regex(""""username"\s*:\s*"([A-Za-z0-9._]+)"""").find(html)
            ?: Regex("""\\"username\\"\s*:\s*\\"([A-Za-z0-9._]+)\\"""").find(html)
        val author = authorMatch?.groupValues?.getOrNull(1)
        val durationMs = MediaParsingUtils.extractDurationMsFromHtml(html)
        val maxHeight = versionStreams.firstOrNull()?.first ?: 0

        return ParsedInstagramMedia(
            title = cleanTitle,
            thumbnailUrl = cover,
            authorHandle = author,
            durationMs = durationMs,
            hdVideoUrls = hdUrls,
            standardVideoUrls = stdUrls,
            dashVideoUrls = dash.videoUrls,
            directAudioUrls = dash.audioUrls,
            maxHeight = maxHeight
        )
    }

    internal fun parseInstagramJsonPayload(rawJson: String): ParsedInstagramMedia? {
        val trimmed = rawJson.trim().removePrefix("for (;;);")
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = JSONObject(trimmed)
            val data = root.optJSONObject("data")
            val mediaObj = data?.optJSONObject("xdt_shortcode_media")
                ?: data?.optJSONObject("shortcode_media")
                ?: root.optJSONObject("graphql")?.optJSONObject("shortcode_media")
                ?: root.optJSONArray("items")?.optJSONObject(0)
                ?: return null

            val versions = mutableListOf<Pair<Int, String>>()
            mediaObj.optJSONArray("video_versions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val u = item.optString("url").let(MediaParsingUtils::ensureHttpsUrl)
                    val w = item.optInt("width", 0)
                    val h = item.optInt("height", 0)
                    if (MediaParsingUtils.isPlayableMediaCandidateUrl(u)) {
                        versions.add((if (h > 0) h else w) to u)
                    }
                }
            }
            val sortedVersions = versions.sortedByDescending { it.first }
            val videoUrl = mediaObj.optString("video_url").takeIf { it.isNotBlank() }
                ?.let(MediaParsingUtils::ensureHttpsUrl)
                ?.takeIf(MediaParsingUtils::isPlayableMediaCandidateUrl)

            val hdList = buildList {
                sortedVersions.firstOrNull()?.second?.let(::add)
                videoUrl?.let(::add)
            }.distinct()

            val stdList = buildList {
                if (sortedVersions.size > 1) add(sortedVersions.last().second)
                videoUrl?.let(::add)
            }.distinct()

            val dashManifest = mediaObj.optJSONObject("dash_info")?.optString("video_dash_manifest")
                ?: mediaObj.optString("video_dash_manifest")
            val dash = if (!dashManifest.isNullOrBlank()) {
                MediaParsingUtils.extractDashMediaStreams(dashManifest)
            } else {
                MediaParsingUtils.DashExtractedStreams()
            }

            val title = mediaObj.optJSONObject("caption")?.optString("text")?.takeIf { it.isNotBlank() }
                ?: mediaObj.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")
                    ?.optJSONObject(0)?.optJSONObject("node")?.optString("text")?.takeIf { it.isNotBlank() }

            val cover = (mediaObj.optString("display_url").takeIf { it.isNotBlank() }
                ?: mediaObj.optString("thumbnail_src").takeIf { it.isNotBlank() }
                ?: mediaObj.optJSONObject("image_versions2")?.optJSONArray("candidates")
                    ?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() })
                ?.let(MediaParsingUtils::ensureHttpsUrl)

            val author = mediaObj.optJSONObject("owner")?.optString("username")?.takeIf { it.isNotBlank() }
                ?: mediaObj.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() }

            val durSec = mediaObj.optDouble("video_duration", -1.0)
            val durMs = if (durSec > 0.0) (durSec * 1000.0).toLong() else -1L

            ParsedInstagramMedia(
                title = title,
                thumbnailUrl = cover,
                authorHandle = author,
                durationMs = durMs,
                hdVideoUrls = hdList,
                standardVideoUrls = stdList,
                dashVideoUrls = dash.videoUrls,
                directAudioUrls = dash.audioUrls,
                maxHeight = sortedVersions.firstOrNull()?.first ?: 0
            )
        }.getOrNull()
    }

    internal fun buildOptionsFromMedia(media: ParsedInstagramMedia): List<MediaFormatOption> {
        val allVideo = media.allVideoUrls
        if (allVideo.isEmpty() && media.directAudioUrls.isEmpty()) return emptyList()

        val options = mutableListOf<MediaFormatOption>()
        if (allVideo.isNotEmpty()) {
            val hdPrimary = media.hdVideoUrls
                .map(MediaParsingUtils::ensureHttpsUrl)
                .firstOrNull(MediaParsingUtils::isPlayableMediaCandidateUrl)
                ?: allVideo.first()

            val hdBadge = when {
                media.maxHeight >= 1080 -> "1080p HD"
                media.maxHeight >= 720 -> "720p HD"
                media.hdVideoUrls.isNotEmpty() -> "High Quality HD"
                else -> "Best Available HD"
            }
            options.add(
                MediaFormatOption(
                    id = "ig_hd",
                    type = DownloadOptionType.HD_DOWNLOAD,
                    label = DownloadOptionType.HD_DOWNLOAD.label,
                    qualityBadge = hdBadge,
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = (listOf(hdPrimary) + allVideo).distinct()
                )
            )

            val stdPrimary = media.standardVideoUrls
                .map(MediaParsingUtils::ensureHttpsUrl)
                .firstOrNull { it != hdPrimary && MediaParsingUtils.isPlayableMediaCandidateUrl(it) }
                ?: allVideo.lastOrNull { it != hdPrimary }
                ?: hdPrimary

            options.add(
                MediaFormatOption(
                    id = "ig_mp4",
                    type = DownloadOptionType.MP4,
                    label = DownloadOptionType.MP4.label,
                    qualityBadge = "Standard MP4",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = (listOf(stdPrimary) + allVideo).distinct()
                )
            )
        }

        val audioUrls = media.directAudioUrls
            .map(MediaParsingUtils::ensureHttpsUrl)
            .filter(MediaParsingUtils::isPlayableMediaCandidateUrl)
            .distinct()

        if (audioUrls.isNotEmpty()) {
            options.add(
                MediaFormatOption(
                    id = "ig_just_mp3_direct",
                    type = DownloadOptionType.JUST_MP3,
                    label = DownloadOptionType.JUST_MP3.label,
                    qualityBadge = "Audio Track",
                    mimeType = "audio/mp4",
                    extension = "m4a",
                    candidateUrls = audioUrls,
                    isAudioOnly = true,
                    requiresAudioExtraction = false,
                    fallbackExtractionUrls = allVideo
                )
            )
        } else if (allVideo.isNotEmpty()) {
            options.add(
                MediaFormatOption(
                    id = "ig_just_mp3",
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

    private fun fetchInstagramGraphQl(
        client: OkHttpClient,
        shortcode: String,
        csrfToken: String
    ): ParsedInstagramMedia? {
        val docIds = listOf("10015901848480474", "8845758582119845")
        val variables = """{"shortcode":"$shortcode","fetch_tagged_user_count":null,"hoisted_comment_id":null,"hoisted_reply_id":null}"""
        val endpoints = listOf(
            "https://www.instagram.com/graphql/query",
            "https://www.instagram.com/api/graphql"
        )
        for (docId in docIds) {
            for (endpoint in endpoints) {
                val parsed = runCatching {
                    val body = FormBody.Builder()
                        .add("variables", variables)
                        .add("doc_id", docId)
                        .build()
                    val req = Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", MediaParsingUtils.DESKTOP_BROWSER_UA)
                        .header("X-IG-App-ID", IG_WEB_APP_ID)
                        .header("X-ASBD-ID", IG_ASBD_ID)
                        .header("X-CSRFToken", csrfToken)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .header("Referer", "https://www.instagram.com/reel/$shortcode/")
                        .header("Origin", "https://www.instagram.com")
                        .header("Accept", "*/*")
                        .post(body)
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            parseInstagramJsonPayload(resp.body?.string().orEmpty())
                        } else {
                            null
                        }
                    }
                }.getOrNull()
                if (parsed != null && parsed.allProgressiveUrls.isNotEmpty()) {
                    return parsed
                }
            }
        }
        return null
    }

    private fun extractVideoVersionsFromText(text: String): List<Pair<Int, String>> {
        val results = mutableListOf<Pair<Int, String>>()
        val arrayRegex = Regex(
            """(?:\\")?video_versions(?:\\")?\s*:\s*(\[[^\]]+\])""",
            RegexOption.IGNORE_CASE
        )
        arrayRegex.findAll(text).forEach { match ->
            val rawArray = match.groupValues.getOrNull(1) ?: return@forEach
            val cleanJson = if (rawArray.contains("\\\"")) {
                rawArray.replace("\\\"", "\"").replace("\\\\/", "\\/")
            } else {
                rawArray
            }
            runCatching {
                val arr = JSONArray(cleanJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = MediaParsingUtils.ensureHttpsUrl(obj.optString("url"))
                    val w = obj.optInt("width", 0)
                    val h = obj.optInt("height", 0)
                    if (MediaParsingUtils.isPlayableMediaCandidateUrl(u)) {
                        results.add((if (h > 0) h else w) to u)
                    }
                }
            }
        }
        return results.sortedByDescending { it.first }.distinctBy { it.second }
    }

    private fun normalizeInstagramUrl(url: String): String {
        val clean = MediaParsingUtils.ensureHttpsUrl(url)
        val match = shortcodeRegex.find(clean)
        return if (match != null) {
            val code = match.groupValues[1]
            val kind = if (clean.contains("/p/", ignoreCase = true)) "p" else "reel"
            "https://www.instagram.com/$kind/$code/"
        } else {
            clean
        }
    }

    private fun extractShortcode(url: String): String? {
        return shortcodeRegex.find(url)?.groupValues?.getOrNull(1)
    }

    private fun mergeInstagram(
        base: ParsedInstagramMedia,
        extra: ParsedInstagramMedia
    ): ParsedInstagramMedia {
        return ParsedInstagramMedia(
            title = base.title ?: extra.title,
            thumbnailUrl = base.thumbnailUrl ?: extra.thumbnailUrl,
            authorHandle = base.authorHandle ?: extra.authorHandle,
            durationMs = if (base.durationMs > 0L) base.durationMs else extra.durationMs,
            hdVideoUrls = (base.hdVideoUrls + extra.hdVideoUrls).distinct(),
            standardVideoUrls = (base.standardVideoUrls + extra.standardVideoUrls).distinct(),
            dashVideoUrls = (base.dashVideoUrls + extra.dashVideoUrls).distinct(),
            directAudioUrls = (base.directAudioUrls + extra.directAudioUrls).distinct(),
            maxHeight = maxOf(base.maxHeight, extra.maxHeight)
        )
    }
}
