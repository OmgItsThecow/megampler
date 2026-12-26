package com.deckchop.app.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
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

    private const val INV_32768 = 1f / 32768f

    /**
     * Memory-efficient decoder: pre-sizes from container duration when available,
     * bulk-copies PCM buffers, and downmixes to mono on-the-fly into a single ShortArray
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
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            val initialCapacity = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                val durationUs = format.getLong(MediaFormat.KEY_DURATION).coerceIn(0L, 600_000_000L)
                val est = ((durationUs * sampleRate) / 1_000_000L).toInt() + sampleRate
                est.coerceIn(sampleRate * 5, sampleRate * 600)
            } else {
                sampleRate * 30
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var monoBuffer = ShortArray(initialCapacity)
            var monoCount = 0
            var scratch = ShortArray(8192)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                coroutineContext.ensureActive()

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
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }

                    outputIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)!!
                        if (bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val shortBuf = outputBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val totalShorts = shortBuf.remaining()
                            val frames = totalShorts / channels

                            if (frames > 0) {
                                if (monoCount + frames > monoBuffer.size) {
                                    // Grow by 1.5x to keep peak RAM low on constrained devices
                                    val grown = monoBuffer.size + (monoBuffer.size ushr 1)
                                    val newCap = max(grown, monoCount + frames)
                                    monoBuffer = monoBuffer.copyOf(newCap)
                                }

                                if (channels == 1) {
                                    shortBuf.get(monoBuffer, monoCount, frames)
                                    monoCount += frames
                                } else {
                                    if (scratch.size < totalShorts) {
                                        scratch = ShortArray(totalShorts)
                                    }
                                    shortBuf.get(scratch, 0, totalShorts)

                                    if (channels == 2) {
                                        var src = 0
                                        var dst = monoCount
                                        val dstEnd = monoCount + frames
                                        while (dst < dstEnd) {
                                            monoBuffer[dst++] = ((scratch[src].toInt() + scratch[src + 1].toInt()) shr 1).toShort()
                                            src += 2
                                        }
                                        monoCount = dstEnd
                                    } else {
                                        var src = 0
                                        var dst = monoCount
                                        val dstEnd = monoCount + frames
                                        while (dst < dstEnd) {
                                            var sum = 0
                                            for (ch in 0 until channels) {
                                                sum += scratch[src++]
                                            }
                                            monoBuffer[dst++] = (sum / channels).toShort()
                                        }
                                        monoCount = dstEnd
                                    }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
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
        val total = samples.size
        if (total == 0) return FloatArray(0)
        val peaks = FloatArray(targetBuckets)
        for (i in 0 until targetBuckets) {
            val start = ((i.toLong() * total) / targetBuckets).toInt()
            val end = max(start + 1, (((i + 1).toLong() * total) / targetBuckets).toInt()).coerceAtMost(total)
            var maxAbs = 0
            var j = start
            while (j < end) {
                val s = samples[j].toInt()
                val a = if (s < 0) -s else s
                if (a > maxAbs) maxAbs = a
                j++
            }
            peaks[i] = maxAbs * INV_32768
        }
        return peaks
    }
}
