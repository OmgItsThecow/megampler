package com.deckchop.app.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

data class DecodedAudio(
    val samples: ShortArray,
    val sampleRate: Int,
    val channels: Int,
    val durationMs: Long,
    val waveformPeaks: FloatArray,
    val title: String
)

object AudioDecoder {

    /**
     * Memory-efficient decoder: downmixes to mono on-the-fly into a growable ShortArray
     * so low-RAM devices never hold duplicate stereo ByteArray + ShortArray buffers.
     */
    suspend fun decode(context: Context, uri: Uri, title: String): DecodedAudio = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)

            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = trackFormat
                    break
                }
            }

            require(audioTrackIndex >= 0 && format != null) { "No audio track found in file" }
            extractor.selectTrack(audioTrackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // Estimate capacity (~30s initial) and grow dynamically
            var monoBuffer = ShortArray(sampleRate * 30)
            var monoCount = 0

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)!!
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outputIndex >= 0) {
                    val outputBuffer = codec.getOutputBuffer(outputIndex)!!
                    if (bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val shortBuf = outputBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalShorts = shortBuf.remaining()
                        val frames = totalShorts / channels

                        if (monoCount + frames > monoBuffer.size) {
                            val newCap = max(monoBuffer.size * 2, monoCount + frames)
                            monoBuffer = monoBuffer.copyOf(newCap)
                        }

                        if (channels == 1) {
                            shortBuf.get(monoBuffer, monoCount, frames)
                            monoCount += frames
                        } else {
                            for (f in 0 until frames) {
                                var sum = 0
                                for (ch in 0 until channels) {
                                    sum += shortBuf.get()
                                }
                                monoBuffer[monoCount++] = (sum / channels).toShort()
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            val finalSamples = if (monoCount == monoBuffer.size) monoBuffer else monoBuffer.copyOf(monoCount)
            val durationMs = (finalSamples.size.toLong() * 1000L) / sampleRate
            val waveformPeaks = computeWaveformPeaks(finalSamples, targetBuckets = 240)

            DecodedAudio(
                samples = finalSamples,
                sampleRate = sampleRate,
                channels = 1,
                durationMs = durationMs,
                waveformPeaks = waveformPeaks,
                title = title
            )
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) { }
            try {
                extractor.release()
            } catch (_: Exception) { }
        }
    }

    private fun computeWaveformPeaks(samples: ShortArray, targetBuckets: Int): FloatArray {
        if (samples.isEmpty()) return FloatArray(targetBuckets)
        val peaks = FloatArray(targetBuckets)
        val bucketSize = max(1, samples.size / targetBuckets)
        for (i in 0 until targetBuckets) {
            val start = i * bucketSize
            val end = minOf(samples.size, start + bucketSize)
            var maxVal = 0f
            for (j in start until end) {
                val v = abs(samples[j].toFloat()) / 32768f
                if (v > maxVal) maxVal = v
            }
            peaks[i] = maxVal
        }
        return peaks
    }
}
