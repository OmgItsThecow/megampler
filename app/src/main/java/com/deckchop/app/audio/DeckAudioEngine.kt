package com.deckchop.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs

data class ChopSlice(
    val index: Int,
    val startSample: Int,
    val endSample: Int,
    val label: String = "PAD ${index + 1}"
)

data class DeckState(
    val isLoaded: Boolean = false,
    val title: String = "NO TRACK LOADED",
    val isPlaying: Boolean = false,
    val positionSamples: Int = 0,
    val totalSamples: Int = 0,
    val sampleRate: Int = 44100,
    val durationMs: Long = 0L,
    val pitchRate: Float = 1.0f, // 0.84f .. 1.16f (±16%)
    val masterVolume: Float = 1.0f,
    val lowGain: Float = 1.0f,
    val midGain: Float = 1.0f,
    val highGain: Float = 1.0f,
    val lowKill: Boolean = false,
    val midKill: Boolean = false,
    val highKill: Boolean = false,
    val loopEnabled: Boolean = false,
    val loopStartSample: Int = 0,
    val loopEndSample: Int = 0,
    val cueSample: Int = 0,
    val activePadIndex: Int? = null,
    val gateMode: Boolean = false, // false = One-shot / jump, true = Play only slice
    val waveformPeaks: FloatArray = FloatArray(300),
    val chops: List<ChopSlice> = emptyList()
)

class DeckAudioEngine {
    private val _state = MutableStateFlow(DeckState())
    val state: StateFlow<DeckState> = _state.asStateFlow()

    private var samples: ShortArray = ShortArray(0)
    private var sampleRate: Int = 44100
    private var isolator: ThreeBandIsolator? = null

    @Volatile private var isRunning = false
    @Volatile private var isPlaying = false
    @Volatile private var playheadPos: Double = 0.0
    @Volatile private var pitchRate: Float = 1.0f
    @Volatile private var masterVolume: Float = 1.0f
    @Volatile private var loopEnabled: Boolean = false
    @Volatile private var loopStart: Int = 0
    @Volatile private var loopEnd: Int = 0
    @Volatile private var sliceStopSample: Int? = null

    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    fun loadAudio(decoded: DecodedAudio) {
        stopPlaybackThread()
        samples = decoded.samples
        sampleRate = decoded.sampleRate
        isolator = ThreeBandIsolator(sampleRate)
        playheadPos = 0.0
        isPlaying = false
        loopEnabled = false
        loopStart = 0
        loopEnd = samples.size
        sliceStopSample = null

        val initialChops = buildEqualChops(8)
        _state.value = DeckState(
            isLoaded = samples.isNotEmpty(),
            title = decoded.title,
            isPlaying = false,
            positionSamples = 0,
            totalSamples = samples.size,
            sampleRate = sampleRate,
            durationMs = decoded.durationMs,
            pitchRate = pitchRate,
            masterVolume = masterVolume,
            waveformPeaks = decoded.waveformPeaks,
            chops = initialChops
        )
        startPlaybackThread()
    }

    private fun startPlaybackThread() {
        if (samples.isEmpty()) return
        isRunning = true

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack?.play()

        audioThread = thread(start = true, name = "DeckAudioThread") {
            val bufferSize = 512
            val outBuffer = ShortArray(bufferSize)
            var uiUpdateCounter = 0

            while (isRunning) {
                if (!isPlaying || samples.isEmpty()) {
                    outBuffer.fill(0)
                    audioTrack?.write(outBuffer, 0, bufferSize)
                    Thread.sleep(10)
                    continue
                }

                val iso = isolator
                val step = pitchRate.toDouble()
                for (i in 0 until bufferSize) {
                    val idx = playheadPos.toInt()
                    if (idx >= samples.size - 1) {
                        if (loopEnabled && loopEnd > loopStart) {
                            playheadPos = loopStart.toDouble()
                        } else {
                            isPlaying = false
                            playheadPos = 0.0
                            outBuffer.fill(0, i, bufferSize)
                            _state.value = _state.value.copy(isPlaying = false, positionSamples = 0, activePadIndex = null)
                            break
                        }
                    }

                    val stopAt = sliceStopSample
                    if (stopAt != null && idx >= stopAt) {
                        isPlaying = false
                        sliceStopSample = null
                        outBuffer.fill(0, i, bufferSize)
                        _state.value = _state.value.copy(isPlaying = false, positionSamples = idx, activePadIndex = null)
                        break
                    }

                    if (loopEnabled && loopEnd > loopStart && idx >= loopEnd) {
                        playheadPos = loopStart.toDouble()
                    }

                    val safeIdx = playheadPos.toInt().coerceIn(0, samples.size - 2)
                    val frac = (playheadPos - safeIdx).toFloat()
                    val s0 = samples[safeIdx].toFloat() / 32768f
                    val s1 = samples[safeIdx + 1].toFloat() / 32768f
                    val interpolated = s0 + (s1 - s0) * frac

                    val processed = (iso?.processSample(interpolated) ?: interpolated) * masterVolume
                    outBuffer[i] = (processed.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

                    playheadPos += step
                }

                audioTrack?.write(outBuffer, 0, bufferSize)

                uiUpdateCounter++
                if (uiUpdateCounter >= 3) {
                    uiUpdateCounter = 0
                    _state.value = _state.value.copy(
                        positionSamples = playheadPos.toInt().coerceIn(0, samples.size)
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        if (samples.isEmpty()) return
        sliceStopSample = null
        isPlaying = !isPlaying
        _state.value = _state.value.copy(isPlaying = isPlaying, activePadIndex = if (isPlaying) _state.value.activePadIndex else null)
    }

    fun play() {
        if (samples.isEmpty()) return
        sliceStopSample = null
        isPlaying = true
        _state.value = _state.value.copy(isPlaying = true)
    }

    fun pause() {
        isPlaying = false
        _state.value = _state.value.copy(isPlaying = false, activePadIndex = null)
    }

    fun cue() {
        if (samples.isEmpty()) return
        val cuePos = _state.value.cueSample
        if (isPlaying) {
            isPlaying = false
            playheadPos = cuePos.toDouble()
            _state.value = _state.value.copy(isPlaying = false, positionSamples = cuePos)
        } else {
            val current = playheadPos.toInt().coerceIn(0, samples.size - 1)
            _state.value = _state.value.copy(cueSample = current)
        }
    }

    fun seekToFraction(fraction: Float) {
        if (samples.isEmpty()) return
        val target = (fraction.coerceIn(0f, 1f) * samples.size).toInt().coerceIn(0, samples.size - 1)
        playheadPos = target.toDouble()
        _state.value = _state.value.copy(positionSamples = target)
    }

    fun jogScratch(deltaSamples: Int) {
        if (samples.isEmpty()) return
        val target = (playheadPos + deltaSamples).toInt().coerceIn(0, samples.size - 1)
        playheadPos = target.toDouble()
        _state.value = _state.value.copy(positionSamples = target)
    }

    fun setPitchRate(rate: Float) {
        val clamped = rate.coerceIn(0.84f, 1.16f)
        pitchRate = clamped
        _state.value = _state.value.copy(pitchRate = clamped)
    }

    fun setMasterVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        masterVolume = clamped
        _state.value = _state.value.copy(masterVolume = clamped)
    }

    fun setLowGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.lowGain = g
        _state.value = _state.value.copy(lowGain = g)
    }

    fun setMidGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.midGain = g
        _state.value = _state.value.copy(midGain = g)
    }

    fun setHighGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.highGain = g
        _state.value = _state.value.copy(highGain = g)
    }

    fun toggleLowKill() {
        val next = !_state.value.lowKill
        isolator?.lowKill = next
        _state.value = _state.value.copy(lowKill = next)
    }

    fun toggleMidKill() {
        val next = !_state.value.midKill
        isolator?.midKill = next
        _state.value = _state.value.copy(midKill = next)
    }

    fun toggleHighKill() {
        val next = !_state.value.highKill
        isolator?.highKill = next
        _state.value = _state.value.copy(highKill = next)
    }

    fun setLoopIn() {
        if (samples.isEmpty()) return
        loopStart = playheadPos.toInt().coerceIn(0, samples.size - 1)
        if (loopEnd <= loopStart) {
            loopEnd = (loopStart + sampleRate * 2).coerceAtMost(samples.size)
        }
        _state.value = _state.value.copy(loopStartSample = loopStart, loopEndSample = loopEnd)
    }

    fun setLoopOut() {
        if (samples.isEmpty()) return
        val out = playheadPos.toInt().coerceIn(0, samples.size)
        if (out > loopStart) {
            loopEnd = out
            loopEnabled = true
            _state.value = _state.value.copy(loopEndSample = loopEnd, loopEnabled = true)
        }
    }

    fun toggleLoop() {
        if (samples.isEmpty()) return
        loopEnabled = !loopEnabled
        _state.value = _state.value.copy(loopEnabled = loopEnabled)
    }

    fun toggleGateMode() {
        _state.value = _state.value.copy(gateMode = !_state.value.gateMode)
    }

    fun autoChopEqual(count: Int = 8) {
        if (samples.isEmpty()) return
        _state.value = _state.value.copy(chops = buildEqualChops(count))
    }

    fun autoChopTransients(count: Int = 8) {
        if (samples.isEmpty()) return
        val windowSize = (sampleRate * 0.05f).toInt().coerceAtLeast(256)
        val energies = mutableListOf<Pair<Int, Float>>()
        var i = 0
        while (i + windowSize < samples.size) {
            var sum = 0f
            for (j in i until i + windowSize) {
                sum += abs(samples[j].toFloat())
            }
            energies.add(i to (sum / windowSize))
            i += windowSize
        }

        // Pick top transient peaks spaced apart by at least 0.25s
        val minSpacing = (sampleRate * 0.25f).toInt()
        val selected = mutableListOf(0)
        val sortedByEnergy = energies.sortedByDescending { it.second }
        for ((pos, _) in sortedByEnergy) {
            if (selected.size >= count) break
            if (selected.none { abs(it - pos) < minSpacing }) {
                selected.add(pos)
            }
        }
        selected.sort()
        while (selected.size < count) {
            selected.add((samples.size * selected.size) / count)
        }

        val chops = selected.mapIndexed { idx, start ->
            val end = if (idx < selected.size - 1) selected[idx + 1] else samples.size
            ChopSlice(index = idx, startSample = start, endSample = end)
        }
        _state.value = _state.value.copy(chops = chops)
    }

    fun setChopAtPlayhead(padIndex: Int) {
        if (samples.isEmpty()) return
        val currentChops = _state.value.chops.toMutableList()
        if (padIndex !in currentChops.indices) return
        val pos = playheadPos.toInt().coerceIn(0, samples.size - 1)
        val old = currentChops[padIndex]
        val end = if (old.endSample > pos) old.endSample else samples.size
        currentChops[padIndex] = old.copy(startSample = pos, endSample = end)
        _state.value = _state.value.copy(chops = currentChops)
    }

    fun triggerPad(padIndex: Int) {
        if (samples.isEmpty()) return
        val chops = _state.value.chops
        if (padIndex !in chops.indices) return
        val chop = chops[padIndex]
        playheadPos = chop.startSample.toDouble()
        sliceStopSample = if (_state.value.gateMode) chop.endSample else null
        isPlaying = true
        _state.value = _state.value.copy(
            isPlaying = true,
            positionSamples = chop.startSample,
            activePadIndex = padIndex
        )
    }

    private fun buildEqualChops(count: Int): List<ChopSlice> {
        if (samples.isEmpty()) return emptyList()
        val sliceLen = samples.size / count
        return List(count) { idx ->
            val start = idx * sliceLen
            val end = if (idx == count - 1) samples.size else (idx + 1) * sliceLen
            ChopSlice(index = idx, startSample = start, endSample = end)
        }
    }

    fun exportChopToWav(context: Context, padIndex: Int, outputUri: Uri): Boolean {
        val chops = _state.value.chops
        if (samples.isEmpty() || padIndex !in chops.indices) return false
        val chop = chops[padIndex]
        val start = chop.startSample.coerceIn(0, samples.size)
        val end = chop.endSample.coerceIn(start, samples.size)
        val sliceCount = end - start
        if (sliceCount <= 0) return false

        return try {
            context.contentResolver.openOutputStream(outputUri)?.use { os ->
                writeWavHeader(os, sliceCount * 2, sampleRate, 1, 16)
                val byteBuf = ByteBuffer.allocate(sliceCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in start until end) {
                    byteBuf.putShort(samples[i])
                }
                os.write(byteBuf.array())
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun writeWavHeader(
        out: OutputStream,
        totalAudioLen: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ) {
        val totalDataLen = totalAudioLen + 36
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(totalDataLen)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16) // Subchunk1Size
        header.putShort(1.toShort()) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * bitsPerSample / 8).toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray())
        header.putInt(totalAudioLen)
        out.write(header.array())
    }

    private fun stopPlaybackThread() {
        isRunning = false
        isPlaying = false
        audioThread?.join(300)
        audioThread = null
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
    }

    fun release() {
        stopPlaybackThread()
    }
}
