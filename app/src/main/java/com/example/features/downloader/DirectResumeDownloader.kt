package com.example.features.downloader

import com.example.core.utils.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

class UrlExpiredException(val httpCode: Int, message: String) : IllegalStateException(message)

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
    private const val MULTI_RANGE_MIN_BYTES = 2L * 1024L * 1024L // >= 2 MB uses parallel chunks
    private const val CHUNK_COUNT = 4
    private const val IO_BUFFER_BYTES = 64 * 1024

    suspend fun downloadWithResume(
        client: OkHttpClient,
        url: String,
        targetPartFile: File,
        expectedETag: String,
        allowMultiRange: Boolean = true,
        onMetaDiscovered: (eTag: String, totalBytes: Long) -> Unit,
        onProgress: (DirectDownloadProgress) -> Unit
    ): Result<DirectDownloadResult> = withContext(Dispatchers.IO) {
        try {
            targetPartFile.parentFile?.mkdirs()

            var remoteETag = expectedETag
            var existingBytes = if (targetPartFile.exists()) targetPartFile.length() else 0L

            // Probe remote metadata using HEAD (silent fallback if blocked)
            val headInfo = runCatching {
                val headReq = Request.Builder()
                    .url(url)
                    .head()
                    .header("Accept", "*/*")
                    .build()
                client.newCall(headReq).execute().use { resp ->
                    when {
                        resp.code == 403 || resp.code == 404 || resp.code == 410 ->
                            throw UrlExpiredException(resp.code, "Download link expired (HTTP ${resp.code}).")
                        resp.isSuccessful -> {
                            HeadProbe(
                                eTag = resp.header("ETag").orEmpty().trim(),
                                contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L,
                                acceptRanges = resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true),
                                mimeType = resp.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
                            )
                        }
                        else -> null
                    }
                }
            }.getOrElse { err ->
                if (err is UrlExpiredException) return@withContext Result.failure(err)
                null
            }

            val headETag = headInfo?.eTag.orEmpty()
            val headLength = headInfo?.contentLength ?: -1L
            val serverSupportsRange = headInfo?.acceptRanges ?: true

            if (headETag.isNotBlank() && expectedETag.isNotBlank() && headETag != expectedETag) {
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

            // Already completely downloaded?
            if (headLength > 0L && existingBytes == headLength && !hasChunkSidecar(targetPartFile)) {
                return@withContext Result.success(
                    DirectDownloadResult(
                        file = targetPartFile,
                        mimeType = headInfo?.mimeType.orEmpty().ifBlank { "application/octet-stream" },
                        totalBytes = existingBytes,
                        eTag = remoteETag
                    )
                )
            }

            // Fast path: Parallel multi-range chunk download for fresh >=2MB range-capable files
            if (allowMultiRange &&
                existingBytes == 0L &&
                serverSupportsRange &&
                headLength >= MULTI_RANGE_MIN_BYTES &&
                !isWebpageMime(headInfo?.mimeType.orEmpty())
            ) {
                val multiResult = downloadParallelRanges(
                    client = client,
                    url = url,
                    targetPartFile = targetPartFile,
                    totalBytes = headLength,
                    mimeType = headInfo?.mimeType.orEmpty().ifBlank { "application/octet-stream" },
                    eTag = remoteETag,
                    onProgress = onProgress
                )
                if (multiResult.isSuccess) {
                    return@withContext multiResult
                }
                val err = multiResult.exceptionOrNull()
                if (err is CancellationException) throw err
                if (err is UrlExpiredException) return@withContext Result.failure(err)
                // Clean partial random-access file only if multi-range failed before falling back to single-stream
                if (targetPartFile.exists()) {
                    targetPartFile.delete()
                }
                existingBytes = 0L
            }

            // Single-stream HTTP Range resume path (rock-solid across pause/update/screen-lock)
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
                if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                    return@withContext Result.failure(
                        UrlExpiredException(resp.code, "Download link expired (HTTP ${resp.code}).")
                    )
                }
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
                if (isWebpageMime(mime)) {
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
                        val buffer = ByteArray(IO_BUFFER_BYTES)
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

    private suspend fun downloadParallelRanges(
        client: OkHttpClient,
        url: String,
        targetPartFile: File,
        totalBytes: Long,
        mimeType: String,
        eTag: String,
        onProgress: (DirectDownloadProgress) -> Unit
    ): Result<DirectDownloadResult> = withContext(Dispatchers.IO) {
        val markerFile = File("${targetPartFile.absolutePath}.multirange")
        try {
            markerFile.writeText(totalBytes.toString())
            // Pre-size target file on disk so each chunk writes strictly within its slice
            RandomAccessFile(targetPartFile, "rw").use { it.setLength(totalBytes) }

            val chunkSize = (totalBytes + CHUNK_COUNT - 1) / CHUNK_COUNT
            val totalDownloaded = AtomicLong(0L)
            val startTime = System.currentTimeMillis()
            val lastEmit = AtomicLong(0L)

            coroutineScope {
                val jobs = (0 until CHUNK_COUNT).mapNotNull { idx ->
                    val start = idx * chunkSize
                    if (start >= totalBytes) return@mapNotNull null
                    val end = ((idx + 1) * chunkSize - 1).coerceAtMost(totalBytes - 1)

                    async(Dispatchers.IO) {
                        val req = Request.Builder()
                            .url(url)
                            .header("Range", "bytes=$start-$end")
                            .header("Accept", "*/*")
                            .apply {
                                if (eTag.isNotBlank()) header("If-Range", eTag)
                            }
                            .get()
                            .build()

                        client.newCall(req).execute().use { resp ->
                            if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                                throw UrlExpiredException(resp.code, "Download link expired (HTTP ${resp.code}).")
                            }
                            if (resp.code != 206) {
                                error("Server did not honor byte range request (HTTP ${resp.code}).")
                            }
                            val body = resp.body ?: error("Empty range response body.")
                            RandomAccessFile(targetPartFile, "rw").use { raf ->
                                raf.seek(start)
                                body.byteStream().use { input ->
                                    val buffer = ByteArray(IO_BUFFER_BYTES)
                                    var read = input.read(buffer)
                                    while (read != -1) {
                                        currentCoroutineContext().ensureActive()
                                        raf.write(buffer, 0, read)
                                        val soFar = totalDownloaded.addAndGet(read.toLong())
                                        val now = System.currentTimeMillis()
                                        val prev = lastEmit.get()
                                        if ((now - prev >= 250L && lastEmit.compareAndSet(prev, now)) || soFar >= totalBytes) {
                                            emitProgress(soFar, totalBytes, startTime, 0L, onProgress)
                                        }
                                        read = input.read(buffer)
                                    }
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }

            markerFile.delete()
            Result.success(
                DirectDownloadResult(
                    file = targetPartFile,
                    mimeType = mimeType,
                    totalBytes = totalBytes,
                    eTag = eTag
                )
            )
        } catch (e: CancellationException) {
            markerFile.delete()
            targetPartFile.delete()
            throw e
        } catch (e: Exception) {
            markerFile.delete()
            Result.failure(e)
        }
    }

    private fun hasChunkSidecar(targetPartFile: File): Boolean {
        return File("${targetPartFile.absolutePath}.multirange").exists()
    }

    private fun isWebpageMime(mime: String): Boolean {
        return mime == "text/html" || mime == "application/json" || mime == "application/xhtml+xml"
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
            RemoteExtractorClient.formatEtaSeconds(((total - downloaded) / bytesPerSec).toLong())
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

    private data class HeadProbe(
        val eTag: String,
        val contentLength: Long,
        val acceptRanges: Boolean,
        val mimeType: String
    )
}
