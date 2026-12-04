package com.example.features.downloader.providers

import org.json.JSONObject
import java.io.BufferedReader

internal object MediaParsingUtils {
    const val MOBILE_BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    const val DESKTOP_BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val META_CRAWLER_UA =
        "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"

    private const val MAX_HTML_CHARS = 2_500_000

    fun readHtmlLimited(reader: BufferedReader?): String {
        if (reader == null) return ""
        return reader.use {
            val sb = StringBuilder()
            val buf = CharArray(16 * 1024)
            while (sb.length < MAX_HTML_CHARS) {
                val read = it.read(buf)
                if (read == -1) break
                sb.append(buf, 0, read)
            }
            sb.toString()
        }
    }

    fun extractScriptJsonById(html: String, scriptId: String): String? {
        val pattern = Regex(
            """<script[^>]+id=["']${Regex.escape(scriptId)}["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        return pattern.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun extractMetaContent(html: String, property: String): String? {
        val pattern1 = Regex(
            """<meta[^>]+(?:property|name)=["']${Regex.escape(property)}["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        val pattern2 = Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']${Regex.escape(property)}["']""",
            RegexOption.IGNORE_CASE
        )
        val raw = (pattern1.find(html) ?: pattern2.find(html))
            ?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return decodeHtmlEntities(raw)
    }

    fun extractTitleTag(html: String): String? {
        val pattern = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
        val raw = pattern.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return decodeHtmlEntities(raw)
    }

    fun extractVideoUrlsFromHtml(html: String, fieldNames: List<String>): List<String> {
        val found = mutableListOf<String>()
        listOf("og:video:secure_url", "og:video", "og:video:url", "twitter:player:stream").forEach { prop ->
            extractMetaContent(html, prop)?.let { found.add(unescapeUrl(it)) }
        }

        if (fieldNames.isNotEmpty()) {
            val joined = fieldNames.joinToString("|") { Regex.escape(it) }
            // Match standard JSON: "fieldName":"https:\/\/..."
            val jsonFieldRegex = Regex(
                """"(?:$joined)"\s*:\s*"((?:https?:|https?:\\+/)[^"]+)"""",
                RegexOption.IGNORE_CASE
            )
            jsonFieldRegex.findAll(html).forEach { match ->
                match.groupValues.getOrNull(1)?.let { found.add(unescapeUrl(it)) }
            }

            // Match double-escaped JSON inside JS/HTML strings: \"fieldName\":\"https:\\\/\\\/...\"
            val escapedJsonFieldRegex = Regex(
                """\\"(?:$joined)\\"\s*:\s*\\"((?:https?:|https?:\\+/)[^"\\]*(?:\\.[^"\\]*)*)\\"""",
                RegexOption.IGNORE_CASE
            )
            escapedJsonFieldRegex.findAll(html).forEach { match ->
                match.groupValues.getOrNull(1)?.let { found.add(unescapeUrl(it)) }
            }
        }

        val videoTagRegex = Regex(
            """<(?:video|source)[^>]+src=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        videoTagRegex.findAll(html).forEach { match ->
            match.groupValues.getOrNull(1)?.let { found.add(unescapeUrl(it)) }
        }

        return found
            .map(::ensureHttpsUrl)
            .filter { isPlayableMediaCandidateUrl(it) }
            .distinct()
    }

    fun isPlayableMediaCandidateUrl(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        val lower = url.lowercase()
        if (lower.contains("static.") && !lower.contains(".mp4")) return false
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) {
            return false
        }
        return true
    }

    data class DashExtractedStreams(
        val videoUrls: List<String> = emptyList(),
        val audioUrls: List<String> = emptyList()
    )

    fun extractDashMediaStreams(rawHtmlOrJson: String): DashExtractedStreams {
        if (!rawHtmlOrJson.contains("<MPD", ignoreCase = true) &&
            !rawHtmlOrJson.contains("\\u003CMPD", ignoreCase = true) &&
            !rawHtmlOrJson.contains("BaseURL", ignoreCase = true)
        ) {
            return DashExtractedStreams()
        }

        val unescaped = rawHtmlOrJson
            .replace("\\\\u003C", "<")
            .replace("\\\\u003E", ">")
            .replace("\\u003C", "<")
            .replace("\\u003c", "<")
            .replace("\\u003E", ">")
            .replace("\\u003e", ">")
            .replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\/", "/")
            .replace("\\\"", "\"")
            .replace("&amp;", "&")

        val videoCandidates = mutableListOf<Pair<Int, String>>()
        val audioCandidates = mutableListOf<Pair<Int, String>>()

        val adaptationRegex = Regex(
            """<AdaptationSet([^>]*)>(.*?)</AdaptationSet>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val repRegex = Regex(
            """<Representation([^>]*)>.*?<BaseURL[^>]*>([^<]+)</BaseURL>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        adaptationRegex.findAll(unescaped).forEach { setMatch ->
            val setAttrs = setMatch.groupValues[1]
            val setBody = setMatch.groupValues[2]
            val isAudioSet = setAttrs.contains("audio", ignoreCase = true)
            val isVideoSet = setAttrs.contains("video", ignoreCase = true)

            repRegex.findAll(setBody).forEach { repMatch ->
                val repAttrs = repMatch.groupValues[1]
                val rawUrl = ensureHttpsUrl(repMatch.groupValues[2])
                if (!rawUrl.startsWith("https://")) return@forEach

                val bandwidth = Regex("""bandwidth=["'](\d+)["']""", RegexOption.IGNORE_CASE)
                    .find(repAttrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val isAudioRep = isAudioSet || repAttrs.contains("audio/", ignoreCase = true) ||
                    repAttrs.contains("mp4a", ignoreCase = true)
                val isVideoRep = !isAudioRep && (isVideoSet || repAttrs.contains("video/", ignoreCase = true) ||
                    repAttrs.contains("avc", ignoreCase = true) || repAttrs.contains("vp9", ignoreCase = true))

                if (isAudioRep) {
                    audioCandidates.add(bandwidth to rawUrl)
                } else if (isVideoRep) {
                    videoCandidates.add(bandwidth to rawUrl)
                }
            }
        }

        return DashExtractedStreams(
            videoUrls = videoCandidates.sortedByDescending { it.first }.map { it.second }.distinct(),
            audioUrls = audioCandidates.sortedByDescending { it.first }.map { it.second }.distinct()
        )
    }

    fun extractDurationMsFromHtml(html: String): Long {
        extractMetaContent(html, "video:duration")?.toLongOrNull()?.let { sec ->
            if (sec > 0L) return sec * 1000L
        }
        val msRegex = Regex(""""(?:playable_duration_in_ms|durationMs|video_duration_ms)"\s*:\s*(\d+)""")
        msRegex.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { ms ->
            if (ms > 0L) return ms
        }
        val secRegex = Regex(""""(?:video_duration|duration)"\s*:\s*(\d+(?:\.\d+)?)""")
        secRegex.find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { sec ->
            if (sec > 0.0) return (sec * 1000.0).toLong()
        }
        return -1L
    }

    fun decodeHtmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&#x26;", "&")
            .replace("&#38;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }

    fun unescapeUrl(raw: String): String {
        var result = raw.trim()
        // Handle double-escaped sequences first, then single-escaped sequences
        repeat(2) {
            result = result
                .replace("\\\\u0026", "&")
                .replace("\\u0026", "&")
                .replace("\\\\u002F", "/")
                .replace("\\u002F", "/")
                .replace("\\u002f", "/")
                .replace("\\\\u003D", "=")
                .replace("\\u003D", "=")
                .replace("\\u003d", "=")
                .replace("\\\\u003F", "?")
                .replace("\\u003F", "?")
                .replace("\\u003f", "?")
                .replace("\\\\u0025", "%")
                .replace("\\u0025", "%")
                .replace("\\x26", "&")
                .replace("\\x3D", "=")
                .replace("\\x3d", "=")
                .replace("\\x2F", "/")
                .replace("\\x2f", "/")
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("&#x26;", "&")
                .replace("&#38;", "&")
        }
        return result.trim().trimEnd('\\')
    }

    fun ensureHttpsUrl(raw: String): String {
        val cleaned = unescapeUrl(raw)
        return when {
            cleaned.startsWith("//") -> "https:$cleaned"
            cleaned.startsWith("http://", ignoreCase = true) -> "https://" + cleaned.substring(7)
            else -> cleaned
        }
    }

    fun findJsonObjectWithKey(obj: JSONObject, targetKey: String, depth: Int = 0): JSONObject? {
        if (depth > 7) return null
        if (obj.has(targetKey) && obj.optJSONObject(targetKey) != null && obj.has("desc")) {
            return obj
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val child = obj.optJSONObject(k)
            if (child != null) {
                val found = findJsonObjectWithKey(child, targetKey, depth + 1)
                if (found != null) return found
            }
        }
        return null
    }
}
