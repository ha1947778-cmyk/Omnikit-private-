package com.example.features.downloader

import com.example.core.utils.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

data class DirectDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val percent: Int,
    val speedText: String,
    val etaText: String
)

data class DirectDownloadResult(
    val file: File,
    val mimeType: String,
    val totalBytes: Long,
    val eTag: String
)

object DirectResumeDownloader {

    suspend fun downloadWithResume(
        client: OkHttpClient,
        url: String,
        targetPartFile: File,
        expectedETag: String,
        onMetaDiscovered: (eTag: String, totalBytes: Long) -> Unit,
        onProgress: (DirectDownloadProgress) -> Unit
    ): Result<DirectDownloadResult> = withContext(Dispatchers.IO) {
        try {
            targetPartFile.parentFile?.mkdirs()

            var remoteETag = expectedETag
            var existingBytes = if (targetPartFile.exists()) targetPartFile.length() else 0L

            // Probe remote metadata using HEAD (fall back silently if blocked)
            val headInfo = runCatching {
                val headReq = Request.Builder()
                    .url(url)
                    .head()
                    .header("Accept", "*/*")
                    .build()
                client.newCall(headReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        Triple(
                            resp.header("ETag").orEmpty().trim(),
                            resp.header("Content-Length")?.toLongOrNull() ?: -1L,
                            resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                        )
                    } else null
                }
            }.getOrNull()

            val headETag = headInfo?.first.orEmpty()
            val headLength = headInfo?.second ?: -1L
            val serverSupportsRange = headInfo?.third ?: true

            if (headETag.isNotBlank() && expectedETag.isNotBlank() && headETag != expectedETag) {
                // Remote file changed; restart cleanly
                targetPartFile.delete()
                existingBytes = 0L
            }
            if (headETag.isNotBlank()) remoteETag = headETag
            if (headLength > 0L && existingBytes > headLength) {
                targetPartFile.delete()
                existingBytes = 0L
            }

            if (headLength > 0L || remoteETag.isNotBlank()) {
                onMetaDiscovered(remoteETag, headLength)
            }

            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "*/*")
                .get()

            val attemptingResume = existingBytes > 0L && serverSupportsRange
            if (attemptingResume) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
                if (remoteETag.isNotBlank()) {
                    reqBuilder.header("If-Range", remoteETag)
                }
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206 && resp.code != 416) {
                    return@withContext Result.failure(
                        IllegalStateException("Download failed (HTTP ${resp.code}).")
                    )
                }
                if (resp.code == 416 && headLength > 0L && existingBytes == headLength) {
                    val mime = resp.header("Content-Type").orEmpty().substringBefore(";").trim()
                    return@withContext Result.success(
                        DirectDownloadResult(
                            file = targetPartFile,
                            mimeType = mime.ifBlank { "application/octet-stream" },
                            totalBytes = existingBytes,
                            eTag = remoteETag
                        )
                    )
                }

                val mime = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                if (mime == "text/html" || mime == "application/json") {
                    return@withContext Result.failure(
                        IllegalStateException("Server returned a webpage instead of a media file.")
                    )
                }

                val respETag = resp.header("ETag").orEmpty().trim().ifBlank { remoteETag }
                val isPartial = resp.code == 206
                val contentLength = resp.body?.contentLength() ?: -1L
                val totalBytes = when {
                    isPartial -> parseTotalFromContentRange(resp.header("Content-Range"))
                        ?: if (contentLength > 0L) existingBytes + contentLength else headLength
                    contentLength > 0L -> contentLength
                    else -> headLength
                }

                onMetaDiscovered(respETag, totalBytes)

                val body = resp.body ?: return@withContext Result.failure(
                    IllegalStateException("Empty response body.")
                )

                var downloaded = if (isPartial) existingBytes else 0L
                val startTime = System.currentTimeMillis()
                var lastEmit = 0L

                val writeStream = if (isPartial) {
                    val raf = RandomAccessFile(targetPartFile, "rw")
                    raf.seek(existingBytes)
                    raf
                } else {
                    null
                }

                try {
                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        if (writeStream != null) {
                            var read = input.read(buffer)
                            while (read != -1) {
                                currentCoroutineContext().ensureActive()
                                writeStream.write(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 250L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                    lastEmit = now
                                    emitProgress(downloaded, totalBytes, startTime, existingBytes, onProgress)
                                }
                                read = input.read(buffer)
                            }
                        } else {
                            FileOutputStream(targetPartFile, false).use { output ->
                                var read = input.read(buffer)
                                while (read != -1) {
                                    currentCoroutineContext().ensureActive()
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 250L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                        lastEmit = now
                                        emitProgress(downloaded, totalBytes, startTime, 0L, onProgress)
                                    }
                                    read = input.read(buffer)
                                }
                                output.flush()
                            }
                        }
                    }
                } finally {
                    runCatching { writeStream?.close() }
                }

                if (downloaded <= 0L) {
                    return@withContext Result.failure(IllegalStateException("Downloaded file is empty."))
                }

                Result.success(
                    DirectDownloadResult(
                        file = targetPartFile,
                        mimeType = mime.ifBlank { "application/octet-stream" },
                        totalBytes = downloaded,
                        eTag = respETag
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val totalPart = header.substringAfter('/', "").trim()
        return totalPart.takeIf { it != "*" }?.toLongOrNull()
    }

    private fun emitProgress(
        downloaded: Long,
        total: Long,
        startTimeMs: Long,
        initialBytes: Long,
        onProgress: (DirectDownloadProgress) -> Unit
    ) {
        val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000.0).coerceAtLeast(0.1)
        val deltaBytes = (downloaded - initialBytes).coerceAtLeast(0L)
        val bytesPerSec = deltaBytes / elapsedSec
        val speedText = if (bytesPerSec > 0) "${FormatUtils.formatFileSize(bytesPerSec.toLong())}/s" else ""
        val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else -1
        val etaText = if (total > downloaded && bytesPerSec > 100.0) {
            YtDlpEngine.formatEtaSeconds(((total - downloaded) / bytesPerSec).toLong())
        } else {
            ""
        }
        onProgress(
            DirectDownloadProgress(
                downloadedBytes = downloaded,
                totalBytes = total,
                percent = pct,
                speedText = speedText,
                etaText = etaText
            )
        )
    }
}
