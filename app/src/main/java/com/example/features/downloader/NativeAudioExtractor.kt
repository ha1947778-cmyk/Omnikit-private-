package com.example.features.downloader

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer

internal object NativeAudioExtractor {

    suspend fun extractAudioTrack(inputVideoFile: File, outputAudioFile: File): Result<File> {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputVideoFile.absolutePath)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }
            if (audioTrackIndex == -1 || audioFormat == null) {
                return Result.failure(IllegalStateException("This video does not contain an audio track."))
            }

            extractor.selectTrack(audioTrackIndex)
            val maxInputSize = runCatching { audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }
                .getOrDefault(512 * 1024)
                .coerceAtLeast(512 * 1024)
            val buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()

            muxer = MediaMuxer(outputAudioFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrackIndex = muxer.addTrack(audioFormat)
            muxer.start()

            while (true) {
                currentCoroutineContext().ensureActive()
                bufferInfo.offset = 0
                bufferInfo.size = extractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) {
                    bufferInfo.size = 0
                    break
                }
                bufferInfo.presentationTimeUs = extractor.sampleTime
                bufferInfo.flags = extractor.sampleFlags
                muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                extractor.advance()
            }

            muxer.stop()
            if (!outputAudioFile.exists() || outputAudioFile.length() <= 0L) {
                Result.failure(IllegalStateException("Unable to extract audio from this video."))
            } else {
                Result.success(outputAudioFile)
            }
        } catch (e: CancellationException) {
            outputAudioFile.delete()
            throw e
        } catch (e: Exception) {
            outputAudioFile.delete()
            Result.failure(IllegalStateException("Audio extraction failed: ${e.localizedMessage ?: "Unsupported codec"}"))
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }
}
