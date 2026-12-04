package com.example.features.downloader.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLDecoder
import java.net.URLEncoder

object FacebookMediaProvider : MediaProvider {

    override val platform: MediaPlatform = MediaPlatform.FACEBOOK

    internal data class ParsedFacebookMedia(
        val title: String? = null,
        val thumbnailUrl: String? = null,
        val durationMs: Long = -1L,
        val hdUrls: List<String> = emptyList(),
        val sdUrls: List<String> = emptyList(),
        val dashVideoUrls: List<String> = emptyList(),
        val directAudioUrls: List<String> = emptyList()
    ) {
        val allProgressiveUrls: List<String>
            get() = (hdUrls + sdUrls)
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
        return h == "facebook.com" || h.endsWith(".facebook.com") || h == "fb.watch" || h == "fb.com"
    }

    override suspend fun resolve(
        client: OkHttpClient,
        cookieJar: CookieJar,
        normalizedUrl: String
    ): Result<ResolvedMediaResult> = withContext(Dispatchers.IO) {
        try {
            var canonicalUrl = rewriteToDesktopFacebook(normalizedUrl)
            var merged = ParsedFacebookMedia()

            // Strategy 1: Desktop Comet SSR request (follows /share/r/, /share/v/, fb.watch redirects)
            runCatching {
                val req = buildDesktopFacebookRequest(canonicalUrl)
                client.newCall(req).execute().use { resp ->
                    val redirected = MediaParsingUtils.ensureHttpsUrl(resp.request.url.toString())
                    if (!redirected.contains("/login", ignoreCase = true)) {
                        canonicalUrl = rewriteToDesktopFacebook(redirected)
                    }
                    if (resp.isSuccessful) {
                        val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                        merged = mergeFacebook(merged, extractFromHtml(html))
                    }
                }
            }

            // If a share link redirected to a reel/watch URL on a mobile host, fetch Desktop www.facebook.com directly
            if (merged.allProgressiveUrls.isEmpty() && canonicalUrl != normalizedUrl) {
                runCatching {
                    val req = buildDesktopFacebookRequest(canonicalUrl)
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                            merged = mergeFacebook(merged, extractFromHtml(html))
                        }
                    }
                }
            }

            // Strategy 2: Facebook Public Video Plugin Embed
            if (merged.allProgressiveUrls.isEmpty()) {
                val encodedHref = URLEncoder.encode(canonicalUrl, "UTF-8")
                val embedUrl = "https://www.facebook.com/plugins/video.php?href=$encodedHref&show_text=false"
                runCatching {
                    val req = buildDesktopFacebookRequest(embedUrl, referer = "https://www.facebook.com/")
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                            merged = mergeFacebook(merged, extractFromHtml(html))
                        }
                    }
                }
            }

            // Strategy 3: mbasic.facebook.com video_redirect/?src=... fallback
            if (merged.allProgressiveUrls.isEmpty()) {
                val mbasicUrl = rewriteToMbasicFacebook(canonicalUrl)
                runCatching {
                    val req = Request.Builder()
                        .url(mbasicUrl)
                        .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                            merged = mergeFacebook(merged, extractFromHtml(html))
                        }
                    }
                }
            }

            // Strategy 4: Crawler UA fallback for og:video SSR tags
            if (merged.allProgressiveUrls.isEmpty()) {
                runCatching {
                    val req = Request.Builder()
                        .url(canonicalUrl)
                        .header("User-Agent", MediaParsingUtils.META_CRAWLER_UA)
                        .header("Accept", "text/html")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                            merged = mergeFacebook(merged, extractFromHtml(html))
                        }
                    }
                }
            }

            val options = buildOptionsFromMedia(merged)
            if (options.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "This Facebook Reel or video is private, login-restricted, or did not expose a public video stream."
                    )
                )
            }

            val finalTitle = merged.title
                ?.takeIf { it.isNotBlank() && !it.equals("Facebook", ignoreCase = true) }
                ?: "Facebook Reel"

            Result.success(
                ResolvedMediaResult(
                    platform = MediaPlatform.FACEBOOK,
                    sourceUrl = canonicalUrl,
                    title = finalTitle,
                    thumbnailUrl = merged.thumbnailUrl,
                    durationMs = merged.durationMs,
                    options = options,
                    refererUrl = "https://www.facebook.com/",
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

    internal fun parseFacebookHtml(
        html: String,
        sourceUrl: String,
        cookieJar: CookieJar? = null
    ): ResolvedMediaResult? {
        val parsed = extractFromHtml(html)
        val options = buildOptionsFromMedia(parsed)
        if (options.isEmpty()) return null
        val finalTitle = parsed.title
            ?.takeIf { it.isNotBlank() && !it.equals("Facebook", ignoreCase = true) }
            ?: "Facebook Reel"
        return ResolvedMediaResult(
            platform = MediaPlatform.FACEBOOK,
            sourceUrl = sourceUrl,
            title = finalTitle,
            thumbnailUrl = parsed.thumbnailUrl,
            durationMs = parsed.durationMs,
            options = options,
            refererUrl = "https://www.facebook.com/",
            sessionCookieJar = cookieJar,
            userAgentOverride = MediaParsingUtils.DESKTOP_BROWSER_UA
        )
    }

    internal fun extractFromHtml(html: String): ParsedFacebookMedia {
        if (html.isBlank()) return ParsedFacebookMedia()

        val progressivePair = extractProgressiveUrlsFromHtml(html)
        val hdCandidates = buildList {
            addAll(progressivePair.first)
            addAll(
                MediaParsingUtils.extractVideoUrlsFromHtml(
                    html,
                    listOf("browser_native_hd_url", "playable_url_quality_hd", "hd_src", "hd_src_no_ratelimit")
                )
            )
        }.map(MediaParsingUtils::ensureHttpsUrl)
            .filter(MediaParsingUtils::isPlayableMediaCandidateUrl)
            .distinct()

        val redirectUrls = extractVideoRedirectUrls(html)

        val sdCandidates = buildList {
            addAll(progressivePair.second)
            addAll(
                MediaParsingUtils.extractVideoUrlsFromHtml(
                    html,
                    listOf(
                        "browser_native_sd_url",
                        "playable_url",
                        "sd_src",
                        "sd_src_no_ratelimit",
                        "video_url",
                        "contentUrl"
                    )
                )
            )
            addAll(redirectUrls)
        }.map(MediaParsingUtils::ensureHttpsUrl)
            .filter(MediaParsingUtils::isPlayableMediaCandidateUrl)
            .distinct()

        val dash = MediaParsingUtils.extractDashMediaStreams(html)

        val rawTitle = MediaParsingUtils.extractMetaContent(html, "og:title")
            ?: MediaParsingUtils.extractTitleTag(html)
        val cleanTitle = rawTitle
            ?.removeSuffix("| Facebook")
            ?.removeSuffix("- Facebook")
            ?.trim()
            ?.takeIf {
                it.isNotBlank() &&
                    !it.equals("Facebook", ignoreCase = true) &&
                    !it.startsWith("Log in", ignoreCase = true)
            }

        val cover = MediaParsingUtils.extractMetaContent(html, "og:image")
            ?.let(MediaParsingUtils::ensureHttpsUrl)
        val durationMs = MediaParsingUtils.extractDurationMsFromHtml(html)

        return ParsedFacebookMedia(
            title = cleanTitle,
            thumbnailUrl = cover,
            durationMs = durationMs,
            hdUrls = hdCandidates,
            sdUrls = sdCandidates,
            dashVideoUrls = dash.videoUrls,
            directAudioUrls = dash.audioUrls
        )
    }

    internal fun buildOptionsFromMedia(media: ParsedFacebookMedia): List<MediaFormatOption> {
        val allVideo = media.allVideoUrls
        if (allVideo.isEmpty() && media.directAudioUrls.isEmpty()) return emptyList()

        val options = mutableListOf<MediaFormatOption>()
        if (allVideo.isNotEmpty()) {
            val primaryHd = media.hdUrls.firstOrNull() ?: allVideo.first()
            options.add(
                MediaFormatOption(
                    id = "fb_hd",
                    type = DownloadOptionType.HD_DOWNLOAD,
                    label = DownloadOptionType.HD_DOWNLOAD.label,
                    qualityBadge = if (media.hdUrls.isNotEmpty()) "HD MP4" else "Best Available HD",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = (listOf(primaryHd) + allVideo).distinct()
                )
            )

            val primarySd = media.sdUrls.firstOrNull { it != primaryHd }
                ?: allVideo.firstOrNull { it != primaryHd }
                ?: primaryHd
            options.add(
                MediaFormatOption(
                    id = "fb_mp4",
                    type = DownloadOptionType.MP4,
                    label = DownloadOptionType.MP4.label,
                    qualityBadge = if (primarySd != primaryHd) "Standard MP4" else "MP4",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    candidateUrls = (listOf(primarySd) + allVideo).distinct()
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
                    id = "fb_just_mp3_direct",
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
                    id = "fb_just_mp3",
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

    private fun extractProgressiveUrlsFromHtml(html: String): Pair<List<String>, List<String>> {
        val hd = mutableListOf<String>()
        val sd = mutableListOf<String>()
        val regex = Regex(""""progressive_urls"\s*:\s*(\[[^\]]+\])""", RegexOption.IGNORE_CASE)
        regex.findAll(html).forEach { match ->
            val rawArray = match.groupValues.getOrNull(1) ?: return@forEach
            runCatching {
                val arr = JSONArray(rawArray)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = MediaParsingUtils.ensureHttpsUrl(obj.optString("progressive_url"))
                    val quality = obj.optJSONObject("metadata")?.optString("quality").orEmpty()
                    if (MediaParsingUtils.isPlayableMediaCandidateUrl(u)) {
                        if (quality.equals("HD", ignoreCase = true)) {
                            hd.add(u)
                        } else {
                            sd.add(u)
                        }
                    }
                }
            }
        }
        return hd.distinct() to sd.distinct()
    }

    private fun extractVideoRedirectUrls(html: String): List<String> {
        val urls = mutableListOf<String>()
        val regex = Regex("""/video_redirect/\?src=([^"&\s<>]+)""", RegexOption.IGNORE_CASE)
        regex.findAll(html).forEach { match ->
            val encoded = match.groupValues.getOrNull(1) ?: return@forEach
            runCatching {
                val decoded = URLDecoder.decode(encoded, "UTF-8")
                val safe = MediaParsingUtils.ensureHttpsUrl(decoded)
                if (MediaParsingUtils.isPlayableMediaCandidateUrl(safe)) {
                    urls.add(safe)
                }
            }
        }
        return urls.distinct()
    }

    private fun buildDesktopFacebookRequest(url: String, referer: String? = null): Request {
        return Request.Builder()
            .url(url)
            .header("User-Agent", MediaParsingUtils.DESKTOP_BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
            }
            .get()
            .build()
    }

    private fun rewriteToDesktopFacebook(url: String): String {
        val safe = MediaParsingUtils.ensureHttpsUrl(url)
        return safe
            .replace("://m.facebook.com", "://www.facebook.com", ignoreCase = true)
            .replace("://mbasic.facebook.com", "://www.facebook.com", ignoreCase = true)
            .replace("://web.facebook.com", "://www.facebook.com", ignoreCase = true)
    }

    private fun rewriteToMbasicFacebook(url: String): String {
        val safe = MediaParsingUtils.ensureHttpsUrl(url)
        return safe
            .replace("://www.facebook.com", "://mbasic.facebook.com", ignoreCase = true)
            .replace("://m.facebook.com", "://mbasic.facebook.com", ignoreCase = true)
            .replace("://web.facebook.com", "://mbasic.facebook.com", ignoreCase = true)
    }

    private fun mergeFacebook(
        base: ParsedFacebookMedia,
        extra: ParsedFacebookMedia
    ): ParsedFacebookMedia {
        return ParsedFacebookMedia(
            title = base.title ?: extra.title,
            thumbnailUrl = base.thumbnailUrl ?: extra.thumbnailUrl,
            durationMs = if (base.durationMs > 0L) base.durationMs else extra.durationMs,
            hdUrls = (base.hdUrls + extra.hdUrls).distinct(),
            sdUrls = (base.sdUrls + extra.sdUrls).distinct(),
            dashVideoUrls = (base.dashVideoUrls + extra.dashVideoUrls).distinct(),
            directAudioUrls = (base.directAudioUrls + extra.directAudioUrls).distinct()
        )
    }
}
