package com.deckchop.app.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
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

    suspend fun decode(context: Context, uri: Uri, title: String): DecodedAudio = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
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
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val outputStream = ByteArrayOutputStream()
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
                    val chunk = ByteArray(bufferInfo.size)
                    outputBuffer.position(bufferInfo.offset)
                    outputBuffer.get(chunk)
                    outputStream.write(chunk)
                }
                codec.releaseOutputBuffer(outputIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputDone = true
                }
            }
        }

        codec.stop()
        codec.release()
        extractor.release()

        val rawBytes = outputStream.toByteArray()
        val shortCount = rawBytes.size / 2
        val allSamples = ShortArray(shortCount)
        ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(allSamples)

        // Convert to mono for unified CDJ/chop processing if stereo, or keep mono
        val monoSamples = if (channels >= 2) {
            val frames = shortCount / channels
            ShortArray(frames) { frame ->
                var sum = 0
                for (ch in 0 until channels) {
                    sum += allSamples[frame * channels + ch]
                }
                (sum / channels).toShort()
            }
        } else {
            allSamples
        }

        val durationMs = (monoSamples.size.toLong() * 1000L) / sampleRate
        val waveformPeaks = computeWaveformPeaks(monoSamples, targetBuckets = 300)

        DecodedAudio(
            samples = monoSamples,
            sampleRate = sampleRate,
            channels = 1,
            durationMs = durationMs,
            waveformPeaks = waveformPeaks,
            title = title
        )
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
