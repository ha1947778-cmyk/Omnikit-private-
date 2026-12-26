package com.example.features.downloader.providers

import android.net.Uri
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

object DirectMediaProvider : MediaProvider {

    override val platform: MediaPlatform = MediaPlatform.DIRECT

    override fun matches(host: String): Boolean = host.isNotBlank()

    override suspend fun resolve(
        client: OkHttpClient,
        cookieJar: CookieJar,
        normalizedUrl: String
    ): Result<ResolvedMediaResult> = withContext(Dispatchers.IO) {
        try {
            val headReq = Request.Builder()
                .url(normalizedUrl)
                .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                .head()
                .build()

            val headResult = runCatching {
                client.newCall(headReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val finalUrl = MediaParsingUtils.ensureHttpsUrl(resp.request.url.toString())
                    val contentType = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                    val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    Triple(finalUrl, contentType, contentLength)
                }
            }.getOrNull()

            if (headResult != null) {
                val (finalUrl, contentType, contentLength) = headResult
                val isDirectBinary = contentType.startsWith("video/") ||
                    contentType.startsWith("audio/") ||
                    contentType.startsWith("image/") ||
                    contentType == "application/pdf" ||
                    contentType == "application/octet-stream"
                if (isDirectBinary) {
                    return@withContext Result.success(
                        buildDirectBinaryResult(finalUrl, contentType, contentLength, cookieJar)
                    )
                }
            }

            val req = Request.Builder()
                .url(normalizedUrl)
                .header("User-Agent", MediaParsingUtils.MOBILE_BROWSER_UA)
                .header("Accept", "text/html,application/xhtml+xml,video/*,audio/*,image/*,*/*;q=0.8")
                .header("Range", "bytes=0-0")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return@withContext Result.failure(
                        IllegalStateException("Remote server returned HTTP ${resp.code}.")
                    )
                }
                val finalUrl = MediaParsingUtils.ensureHttpsUrl(resp.request.url.toString())
                val contentType = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                val rangeTotal = resp.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.takeIf { it != "*" }
                    ?.toLongOrNull()
                val contentLength = rangeTotal ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L

                val isDirectBinary = contentType.startsWith("video/") ||
                    contentType.startsWith("audio/") ||
                    contentType.startsWith("image/") ||
                    contentType == "application/pdf" ||
                    contentType == "application/octet-stream"

                if (isDirectBinary) {
                    val fileName = Uri.parse(finalUrl).lastPathSegment?.takeIf { it.isNotBlank() } ?: "media_file"
                    val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(contentType)
                        ?: fileName.substringAfterLast('.', "").takeIf { it.isNotBlank() }
                        ?: "mp4"

                    val options = when {
                        contentType.startsWith("audio/") -> listOf(
                            MediaFormatOption(
                                id = "direct_audio",
                                type = DownloadOptionType.JUST_MP3,
                                label = DownloadOptionType.JUST_MP3.label,
                                qualityBadge = ext.uppercase(),
                                mimeType = contentType,
                                extension = ext,
                                candidateUrls = listOf(finalUrl),
                                fileSizeBytes = contentLength,
                                isAudioOnly = true
                            )
                        )
                        contentType.startsWith("video/") || contentType == "application/octet-stream" -> listOf(
                            MediaFormatOption(
                                id = "direct_video",
                                type = DownloadOptionType.FULL_QUALITY,
                                label = DownloadOptionType.FULL_QUALITY.label,
                                qualityBadge = ext.uppercase(),
                                mimeType = if (contentType == "application/octet-stream") "video/mp4" else contentType,
                                extension = if (contentType == "application/octet-stream") "mp4" else ext,
                                candidateUrls = listOf(finalUrl),
                                fileSizeBytes = contentLength
                            ),
                            MediaFormatOption(
                                id = "direct_video_mp3",
                                type = DownloadOptionType.JUST_MP3,
                                label = DownloadOptionType.JUST_MP3.label,
                                qualityBadge = "Audio Track",
                                mimeType = "audio/mp4",
                                extension = "m4a",
                                candidateUrls = listOf(finalUrl),
                                isAudioOnly = true,
                                requiresAudioExtraction = true
                            )
                        )
                        else -> listOf(
                            MediaFormatOption(
                                id = "direct_file",
                                type = DownloadOptionType.FULL_QUALITY,
                                label = DownloadOptionType.FULL_QUALITY.label,
                                qualityBadge = ext.uppercase(),
                                mimeType = contentType,
                                extension = ext,
                                candidateUrls = listOf(finalUrl),
                                fileSizeBytes = contentLength
                            )
                        )
                    }

                    return@withContext Result.success(
                        ResolvedMediaResult(
                            platform = MediaPlatform.DIRECT,
                            sourceUrl = finalUrl,
                            title = fileName,
                            thumbnailUrl = if (contentType.startsWith("image/")) finalUrl else null,
                            options = options,
                            refererUrl = finalUrl,
                            sessionCookieJar = cookieJar
                        )
                    )
                }

                val html = MediaParsingUtils.readHtmlLimited(resp.body?.byteStream()?.bufferedReader())
                val title = MediaParsingUtils.extractMetaContent(html, "og:title")
                    ?: MediaParsingUtils.extractTitleTag(html)
                    ?: Uri.parse(finalUrl).host.orEmpty()
                val cover = MediaParsingUtils.extractMetaContent(html, "og:image")
                    ?.let(MediaParsingUtils::ensureHttpsUrl)
                val durationMs = MediaParsingUtils.extractDurationMsFromHtml(html)
                val videoUrls = MediaParsingUtils.extractVideoUrlsFromHtml(
                    html,
                    listOf("video_url", "contentUrl", "playable_url")
                )

                if (videoUrls.isEmpty()) {
                    return@withContext Result.failure(
                        IllegalStateException("No downloadable media stream was found at this URL.")
                    )
                }

                Result.success(
                    ResolvedMediaResult(
                        platform = MediaPlatform.DIRECT,
                        sourceUrl = finalUrl,
                        title = title,
                        thumbnailUrl = cover,
                        durationMs = durationMs,
                        options = listOf(
                            MediaFormatOption(
                                id = "direct_page_mp4",
                                type = DownloadOptionType.MP4,
                                label = DownloadOptionType.MP4.label,
                                qualityBadge = "MP4 Video",
                                mimeType = "video/mp4",
                                extension = "mp4",
                                candidateUrls = videoUrls
                            ),
                            MediaFormatOption(
                                id = "direct_page_mp3",
                                type = DownloadOptionType.JUST_MP3,
                                label = DownloadOptionType.JUST_MP3.label,
                                qualityBadge = "Audio Track",
                                mimeType = "audio/mp4",
                                extension = "m4a",
                                candidateUrls = videoUrls,
                                isAudioOnly = true,
                                requiresAudioExtraction = true
                            )
                        ),
                        refererUrl = finalUrl,
                        sessionCookieJar = cookieJar
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildDirectBinaryResult(
        finalUrl: String,
        contentType: String,
        contentLength: Long,
        cookieJar: CookieJar
    ): ResolvedMediaResult {
        val fileName = Uri.parse(finalUrl).lastPathSegment?.takeIf { it.isNotBlank() } ?: "media_file"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(contentType)
            ?: fileName.substringAfterLast('.', "").takeIf { it.isNotBlank() }
            ?: "mp4"

        val options = when {
            contentType.startsWith("audio/") -> listOf(
                MediaFormatOption(
                    id = "direct_audio",
                    type = DownloadOptionType.JUST_MP3,
                    label = DownloadOptionType.JUST_MP3.label,
                    qualityBadge = ext.uppercase(),
                    mimeType = contentType,
                    extension = ext,
                    candidateUrls = listOf(finalUrl),
                    fileSizeBytes = contentLength,
                    isAudioOnly = true
                )
            )
            contentType.startsWith("video/") || contentType == "application/octet-stream" -> listOf(
                MediaFormatOption(
                    id = "direct_video",
                    type = DownloadOptionType.FULL_QUALITY,
                    label = DownloadOptionType.FULL_QUALITY.label,
                    qualityBadge = ext.uppercase(),
                    mimeType = if (contentType == "application/octet-stream") "video/mp4" else contentType,
                    extension = if (contentType == "application/octet-stream") "mp4" else ext,
                    candidateUrls = listOf(finalUrl),
                    fileSizeBytes = contentLength
                ),
                MediaFormatOption(
                    id = "direct_video_mp3",
                    type = DownloadOptionType.JUST_MP3,
                    label = DownloadOptionType.JUST_MP3.label,
                    qualityBadge = "Audio Track",
                    mimeType = "audio/mp4",
                    extension = "m4a",
                    candidateUrls = listOf(finalUrl),
                    isAudioOnly = true,
                    requiresAudioExtraction = true
                )
            )
            else -> listOf(
                MediaFormatOption(
                    id = "direct_file",
                    type = DownloadOptionType.FULL_QUALITY,
                    label = DownloadOptionType.FULL_QUALITY.label,
                    qualityBadge = ext.uppercase(),
                    mimeType = contentType,
                    extension = ext,
                    candidateUrls = listOf(finalUrl),
                    fileSizeBytes = contentLength
                )
            )
        }

        return ResolvedMediaResult(
            platform = MediaPlatform.DIRECT,
            sourceUrl = finalUrl,
            title = fileName,
            thumbnailUrl = if (contentType.startsWith("image/")) finalUrl else null,
            options = options,
            refererUrl = finalUrl,
            sessionCookieJar = cookieJar
        )
    }
}
