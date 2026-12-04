package com.example.features.downloader.providers

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

enum class MediaPlatform(val label: String) {
    TIKTOK("TikTok"),
    FACEBOOK("Facebook"),
    INSTAGRAM("Instagram"),
    DIRECT("Direct Link")
}

enum class DownloadOptionType(val label: String) {
    HD_DOWNLOAD("HD Download"),
    FULL_QUALITY("Full Quality"),
    MP4("MP4"),
    JUST_MP3("Just MP3")
}

data class MediaFormatOption(
    val id: String,
    val type: DownloadOptionType,
    val label: String,
    val qualityBadge: String,
    val mimeType: String,
    val extension: String,
    val candidateUrls: List<String>,
    val fileSizeBytes: Long = -1L,
    val isAudioOnly: Boolean = false,
    val requiresAudioExtraction: Boolean = false,
    val fallbackExtractionUrls: List<String> = emptyList()
)

data class ResolvedMediaResult(
    val platform: MediaPlatform,
    val sourceUrl: String,
    val title: String,
    val authorHandle: String? = null,
    val thumbnailUrl: String? = null,
    val durationMs: Long = -1L,
    val options: List<MediaFormatOption>,
    val refererUrl: String? = null,
    val sessionCookieJar: CookieJar? = null,
    val userAgentOverride: String? = null
)

data class UrlValidationResult(
    val isValid: Boolean,
    val normalizedUrl: String,
    val platform: MediaPlatform,
    val errorMessage: String? = null
)

internal class InMemorySessionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val existing = store.getOrPut(url.host) { mutableListOf() }
        synchronized(existing) {
            cookies.forEach { cookie ->
                existing.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                existing.add(cookie)
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val collected = mutableListOf<Cookie>()
        store.values.forEach { list ->
            synchronized(list) {
                list.removeAll { it.expiresAt < now }
                list.filterTo(collected) { it.matches(url) }
            }
        }
        return collected
    }

    fun getCookieValue(hostSubstring: String, cookieName: String): String? {
        val now = System.currentTimeMillis()
        store.entries.forEach { (host, list) ->
            if (host.contains(hostSubstring, ignoreCase = true)) {
                synchronized(list) {
                    val match = list.firstOrNull {
                        it.expiresAt >= now && it.name.equals(cookieName, ignoreCase = true)
                    }
                    if (match != null && match.value.isNotBlank()) return match.value
                }
            }
        }
        return null
    }
}

interface MediaProvider {
    val platform: MediaPlatform
    fun matches(host: String): Boolean
    suspend fun resolve(
        client: OkHttpClient,
        cookieJar: CookieJar,
        normalizedUrl: String
    ): Result<ResolvedMediaResult>
}
