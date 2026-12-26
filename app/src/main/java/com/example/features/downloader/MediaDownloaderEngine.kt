package com.example.features.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.example.features.downloader.providers.DirectMediaProvider
import com.example.features.downloader.providers.FacebookMediaProvider
import com.example.features.downloader.providers.InMemorySessionCookieJar
import com.example.features.downloader.providers.InstagramMediaProvider
import com.example.features.downloader.providers.MediaFormatOption
import com.example.features.downloader.providers.MediaParsingUtils
import com.example.features.downloader.providers.MediaPlatform
import com.example.features.downloader.providers.MediaProvider
import com.example.features.downloader.providers.ResolvedMediaResult
import com.example.features.downloader.providers.TikTokMediaProvider
import com.example.features.downloader.providers.UrlValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI

data class DownloadSavedResult(
    val fileName: String,
    val playablePathOrUri: String,
    val displayLocation: String,
    val mimeType: String,
    val sizeBytes: Long
)

object MediaDownloaderEngine {

    private val providers: List<MediaProvider> = listOf(
        TikTokMediaProvider,
        FacebookMediaProvider,
        InstagramMediaProvider,
        DirectMediaProvider
    )

    private val urlInTextRegex = Regex(
        """https?://[^\s<>"'\]\)]+""",
        RegexOption.IGNORE_CASE
    )

    private val bareDomainRegex = Regex(
        """(?:www\.|vt\.|vm\.|m\.|mbasic\.|web\.|l\.)?(?:tiktok\.com|instagram\.com|instagr\.am|facebook\.com|fb\.watch|fb\.com)/[^\s<>"'\]\)]+""",
        RegexOption.IGNORE_CASE
    )

    fun extractUrlFromInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""

        val explicitMatch = urlInTextRegex.find(trimmed)?.value
        val candidate = explicitMatch ?: bareDomainRegex.find(trimmed)?.value?.let { "https://$it" } ?: trimmed
        return candidate.trimEnd('.', ',', ';', ')', ']', '"', '\'', '>', '!')
    }

    fun validateAndClassifyUrl(rawUrl: String): UrlValidationResult {
        val extracted = extractUrlFromInput(rawUrl)
        if (extracted.isEmpty()) {
            return UrlValidationResult(false, "", MediaPlatform.DIRECT, "Paste a media link to continue.")
        }

        val withScheme = if (!extracted.contains("://") && !extracted.startsWith("http", ignoreCase = true)) {
            "https://$extracted"
        } else {
            extracted
        }

        val uri = try {
            URI(withScheme)
        } catch (_: Exception) {
            return UrlValidationResult(false, withScheme, MediaPlatform.DIRECT, "Enter a valid link URL.")
        }

        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https" && scheme != "http") {
            return UrlValidationResult(false, withScheme, MediaPlatform.DIRECT, "Only HTTPS links are supported.")
        }

        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank() || !host.contains('.')) {
            return UrlValidationResult(false, withScheme, MediaPlatform.DIRECT, "Link is missing a valid domain.")
        }

        val matchedProvider = providers.firstOrNull { it.matches(host) } ?: DirectMediaProvider
        val isSocialPlatform = matchedProvider.platform != MediaPlatform.DIRECT
        if (!isSocialPlatform && scheme == "http") {
            return UrlValidationResult(false, withScheme, MediaPlatform.DIRECT, "Only HTTPS links are supported.")
        }

        val normalized = if (scheme == "http") {
            "https://" + withScheme.substringAfter("://")
        } else {
            withScheme
        }

        return UrlValidationResult(
            isValid = true,
            normalizedUrl = normalized,
            platform = matchedProvider.platform
        )
    }

    suspend fun resolveMedia(
        client: OkHttpClient,
        validation: UrlValidationResult
    ): Result<ResolvedMediaResult> = withContext(Dispatchers.IO) {
        val cookieJar = InMemorySessionCookieJar()
        val sessionClient = client.newBuilder().cookieJar(cookieJar).build()
        val provider = providers.firstOrNull { it.platform == validation.platform } ?: DirectMediaProvider
        provider.resolve(sessionClient, cookieJar, validation.normalizedUrl)
    }

    suspend fun downloadOption(
        client: OkHttpClient,
        context: Context,
        resolved: ResolvedMediaResult,
        option: MediaFormatOption,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onProcessing: (statusLabel: String) -> Unit
    ): Result<DownloadSavedResult> = withContext(Dispatchers.IO) {
        if (option.candidateUrls.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No downloadable URL found for this option."))
        }

        val sessionClient = if (resolved.sessionCookieJar != null) {
            client.newBuilder().cookieJar(resolved.sessionCookieJar).build()
        } else {
            client
        }

        val tempDir = File(context.cacheDir, "omnikit_dl_tmp").apply { mkdirs() }
        val baseName = buildSanitizedBaseName(resolved.platform, resolved.authorHandle, resolved.title)
        val userAgent = resolved.userAgentOverride ?: MediaParsingUtils.MOBILE_BROWSER_UA
        var lastError: Throwable? = null

        val attempts: List<Pair<String, Boolean>> = buildList {
            option.candidateUrls.forEach { add(it to option.requiresAudioExtraction) }
            if (!option.requiresAudioExtraction && option.fallbackExtractionUrls.isNotEmpty()) {
                option.fallbackExtractionUrls.forEach { add(it to true) }
            }
        }

        for ((rawCandidate, extractAudio) in attempts) {
            val downloadUrl = MediaParsingUtils.ensureHttpsUrl(rawCandidate)
            if (!downloadUrl.startsWith("https://", ignoreCase = true)) {
                lastError = SecurityException("Non-HTTPS stream blocked.")
                continue
            }

            val rawExt = if (extractAudio) "mp4" else option.extension
            val tempFile = File(tempDir, "${baseName}_${System.nanoTime()}.$rawExt")
            var extractedFile: File? = null

            try {
                val reqBuilder = Request.Builder()
                    .url(downloadUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", "*/*")
                if (!resolved.refererUrl.isNullOrBlank()) {
                    reqBuilder.header("Referer", resolved.refererUrl)
                }

                sessionClient.newCall(reqBuilder.get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastError = IllegalStateException("Download failed (HTTP ${resp.code}).")
                        return@use
                    }
                    val body = resp.body ?: run {
                        lastError = IllegalStateException("Empty media stream received.")
                        return@use
                    }
                    val serverMime = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                    if (serverMime == "text/html" || serverMime == "application/json" || serverMime == "application/xml") {
                        lastError = IllegalStateException("Remote source returned a webpage instead of a media file.")
                        return@use
                    }

                    val total = body.contentLength()
                    var downloaded = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var read = input.read(buffer)
                            while (read != -1) {
                                currentCoroutineContext().ensureActive()
                                output.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, total)
                                read = input.read(buffer)
                            }
                            output.flush()
                        }
                    }

                    if (downloaded <= 0L) {
                        tempFile.delete()
                        lastError = IllegalStateException("Downloaded file was empty.")
                        return@use
                    }

                    val finalSourceFile: File
                    val finalExt: String
                    val finalMime: String

                    if (extractAudio) {
                        onProcessing("Extracting audio...")
                        val audioOut = File(tempDir, "${baseName}_audio_${System.nanoTime()}.m4a")
                        val extractRes = NativeAudioExtractor.extractAudioTrack(tempFile, audioOut)
                        tempFile.delete()
                        if (extractRes.isFailure) {
                            lastError = extractRes.exceptionOrNull()
                            return@use
                        }
                        extractedFile = audioOut
                        finalSourceFile = audioOut
                        finalExt = "m4a"
                        finalMime = "audio/mp4"
                    } else {
                        finalSourceFile = tempFile
                        finalMime = resolveFinalMime(serverMime, option.mimeType)
                        finalExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(finalMime)
                            ?: option.extension
                    }

                    val desiredFileName = "$baseName.$finalExt"
                    val saved = saveToOmnikitDownloads(
                        context = context,
                        sourceFile = finalSourceFile,
                        desiredFileName = desiredFileName,
                        mimeType = finalMime
                    )
                    finalSourceFile.delete()
                    return@withContext Result.success(saved)
                }
            } catch (e: CancellationException) {
                tempFile.delete()
                extractedFile?.delete()
                throw e
            } catch (e: Exception) {
                tempFile.delete()
                extractedFile?.delete()
                lastError = e
            }
        }

        Result.failure(lastError ?: IllegalStateException("Unable to download media from this link."))
    }

    private fun resolveFinalMime(serverMime: String, optionMime: String): String {
        return when {
            serverMime.isNotBlank() && serverMime != "application/octet-stream" -> serverMime
            optionMime.isNotBlank() -> optionMime
            else -> "video/mp4"
        }
    }

    internal fun buildSanitizedBaseName(
        platform: MediaPlatform,
        authorHandle: String?,
        title: String
    ): String {
        val prefix = when (platform) {
            MediaPlatform.DIRECT -> ""
            else -> "${platform.label}_"
        }
        val authorPart = authorHandle
            ?.replace(Regex("[^a-zA-Z0-9_]"), "")
            ?.take(20)
            ?.takeIf { it.isNotBlank() }
            ?.let { "${it}_" }
            .orEmpty()
        val titlePart = title
            .replace(Regex("[^a-zA-Z0-9 ]"), " ")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(36)
            .ifBlank { "media_${System.currentTimeMillis() % 100000}" }
        return "$prefix$authorPart$titlePart".take(64).trim('_')
    }

    internal fun generateUniqueFileName(desiredName: String, existsCheck: (String) -> Boolean): String {
        if (!existsCheck(desiredName)) return desiredName
        val dotIdx = desiredName.lastIndexOf('.')
        val stem = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
        val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
        var counter = 1
        while (counter < 1000) {
            val candidate = "$stem ($counter)$ext"
            if (!existsCheck(candidate)) return candidate
            counter++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    internal fun saveToOmnikitDownloads(
        context: Context,
        sourceFile: File,
        desiredFileName: String,
        mimeType: String
    ): DownloadSavedResult {
        val sizeBytes = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uniqueName = generateUniqueFileName(desiredFileName) { candidate ->
                mediaStoreFileExists(context, candidate)
            }
            val savedViaMediaStore = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, uniqueName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Omnikit")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val itemUri = resolver.insert(collection, values)
                if (itemUri != null) {
                    try {
                        val outStream = resolver.openOutputStream(itemUri)
                            ?: throw IllegalStateException("Could not open MediaStore output stream.")
                        outStream.use { out ->
                            sourceFile.inputStream().use { it.copyTo(out) }
                        }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(itemUri, values, null, null)
                        DownloadSavedResult(
                            fileName = uniqueName,
                            playablePathOrUri = itemUri.toString(),
                            displayLocation = "Download/Omnikit/$uniqueName",
                            mimeType = mimeType,
                            sizeBytes = sizeBytes
                        )
                    } catch (e: Exception) {
                        runCatching { resolver.delete(itemUri, null, null) }
                        throw e
                    }
                } else {
                    null
                }
            }.getOrNull()
            if (savedViaMediaStore != null) return savedViaMediaStore
        }

        val fallbackDir = File(context.filesDir, "Download/Omnikit").apply { mkdirs() }
        val uniqueFallbackName = generateUniqueFileName(desiredFileName) { candidate ->
            File(fallbackDir, candidate).exists()
        }
        val destFile = File(fallbackDir, uniqueFallbackName)
        sourceFile.inputStream().use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        }
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(destFile.absolutePath),
                arrayOf(mimeType),
                null
            )
        }
        return DownloadSavedResult(
            fileName = uniqueFallbackName,
            playablePathOrUri = destFile.absolutePath,
            displayLocation = "Download/Omnikit/$uniqueFallbackName",
            mimeType = mimeType,
            sizeBytes = sizeBytes
        )
    }

    private fun mediaStoreFileExists(context: Context, fileName: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val projection = arrayOf(MediaStore.Downloads._ID)
            val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val args = arrayOf(fileName, "%Omnikit%")
            context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }
}
