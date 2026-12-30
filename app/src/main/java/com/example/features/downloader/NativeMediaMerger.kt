package com.example.features.downloader

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Zero-MB on-device adaptive stream merger using Android's built-in MediaExtractor + MediaMuxer.
 * Replaces bundled FFmpeg (~80-120 MB) for combining MP4 video + AAC/M4A audio streams up to 4K.
 */
object NativeMediaMerger {
    private const val SAMPLE_BUFFER_BYTES = 2 * 1024 * 1024 // 2 MB for high-bitrate 4K keyframes

    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!videoFile.exists() || videoFile.length() == 0L) {
            return@withContext Result.failure(IllegalArgumentException("Video stream file is missing or empty."))
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return@withContext Result.failure(IllegalArgumentException("Audio stream file is missing or empty."))
        }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIndex = findFirstTrack(videoExtractor, "video/")
                ?: return@withContext Result.failure(IllegalStateException("No video track found in stream."))
            val audioTrackIndex = findFirstTrack(audioExtractor, "audio/")
                ?: return@withContext Result.failure(IllegalStateException("No audio track found in stream."))

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)
            val videoMime = videoFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
            val audioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()

            if (!isMp4Compatible(videoMime, audioMime)) {
                return@withContext Result.failure(
                    UnsupportedOperationException(
                        "Incompatible codecs for native MP4 mux ($videoMime + $audioMime). Select a progressive MP4 or WebM format."
                    )
                )
            }

            videoExtractor.selectTrack(videoTrackIndex)
            audioExtractor.selectTrack(audioTrackIndex)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
            val bufferInfo = MediaCodec.BufferInfo()

            var videoSamples = 0L
            var audioSamples = 0L

            videoSamples += copyTrack(videoExtractor, muxer, outVideoTrack, buffer, bufferInfo)
            audioSamples += copyTrack(audioExtractor, muxer, outAudioTrack, buffer, bufferInfo)

            if (videoSamples == 0L && audioSamples == 0L) {
                return@withContext Result.failure(IllegalStateException("Muxer wrote zero media samples."))
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            if (!outputFile.exists() || outputFile.length() == 0L) {
                return@withContext Result.failure(IllegalStateException("Merged MP4 output is empty."))
            }
            Result.success(outputFile)
        } catch (e: Exception) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            Result.failure(e)
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
        }
    }

    fun isMp4Compatible(videoMime: String, audioMime: String): Boolean {
        val videoOk = videoMime.startsWith("video/avc") ||
            videoMime.startsWith("video/hevc") ||
            videoMime.startsWith("video/mp4v-es") ||
            videoMime.startsWith("video/av01")
        val audioOk = audioMime.startsWith("audio/mp4a-latm") ||
            audioMime.startsWith("audio/mpeg")
        return videoOk && audioOk
    }

    private fun findFirstTrack(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return null
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        outputTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo
    ): Long {
        var count = 0L
        var lastPts = 0L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break

            val rawPts = extractor.sampleTime
            val safePts = if (rawPts >= lastPts) rawPts else lastPts
            lastPts = safePts

            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = safePts
            bufferInfo.flags = extractor.sampleFlags

            muxer.writeSampleData(outputTrackIndex, buffer, bufferInfo)
            count++
            if (!extractor.advance()) break
        }
        return count
    }
}
