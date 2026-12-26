package com.deckchop.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.abs

@Immutable
data class ChopSlice(
    val index: Int,
    val startSample: Int,
    val endSample: Int,
    val label: String = "PAD ${index + 1}"
)

@Immutable
class WaveformData(val peaks: FloatArray) {
    val isEmpty: Boolean get() = peaks.isEmpty()

    companion object {
        val EMPTY = WaveformData(FloatArray(0))
    }
}

@Immutable
data class DeckState(
    val isLoaded: Boolean = false,
    val title: String = "NO TRACK LOADED",
    val isPlaying: Boolean = false,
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
    val waveform: WaveformData = WaveformData.EMPTY,
    val chops: List<ChopSlice> = emptyList()
)

class DeckAudioEngine {
    private val _state = MutableStateFlow(DeckState())
    val state: StateFlow<DeckState> = _state.asStateFlow()

    // High-frequency playhead stream separated from DeckState so playback
    // updates only invalidate Canvas draw phases and never recompose the deck UI.
    private val _positionSamples = MutableStateFlow(0)
    val positionSamples: StateFlow<Int> = _positionSamples.asStateFlow()

    @Volatile private var samples: ShortArray = ShortArray(0)
    @Volatile private var sampleRate: Int = 44100
    @Volatile private var isolator: ThreeBandIsolator? = null

    @Volatile private var isRunning = false
    @Volatile private var isPlaying = false
    @Volatile private var currentPlayheadPos: Double = 0.0
    @Volatile private var pitchRate: Float = 1.0f
    @Volatile private var masterVolume: Float = 1.0f
    @Volatile private var crossfaderGain: Float = 1.0f
    @Volatile private var loopEnabled: Boolean = false
    @Volatile private var loopStart: Int = 0
    @Volatile private var loopEnd: Int = 0
    @Volatile private var sliceStopSample: Int = NO_SLICE_STOP

    // Lock-free cross-thread seek/jog channels consumed once per audio buffer
    private val pendingSeekBits = AtomicLong(NO_PENDING_SEEK)
    private val pendingJogDelta = AtomicInteger(0)

    private val playbackLock = ReentrantLock()
    private val playbackCondition = playbackLock.newCondition()
    private val lifecycleLock = Any()

    private var audioThread: Thread? = null
    @Volatile private var audioTrack: AudioTrack? = null

    fun loadAudio(decoded: DecodedAudio) = synchronized(lifecycleLock) {
        stopPlaybackThread()
        samples = decoded.samples
        sampleRate = decoded.sampleRate
        isolator = ThreeBandIsolator(sampleRate)
        currentPlayheadPos = 0.0
        pendingSeekBits.set(NO_PENDING_SEEK)
        pendingJogDelta.set(0)
        isPlaying = false
        loopEnabled = false
        loopStart = 0
        loopEnd = samples.size
        sliceStopSample = NO_SLICE_STOP

        val initialChops = buildEqualChops(samples.size, 8)
        _positionSamples.value = 0
        _state.value = DeckState(
            isLoaded = samples.isNotEmpty(),
            title = decoded.title,
            isPlaying = false,
            totalSamples = samples.size,
            sampleRate = sampleRate,
            durationMs = decoded.durationMs,
            pitchRate = pitchRate,
            masterVolume = masterVolume,
            waveform = WaveformData(decoded.waveformPeaks),
            chops = initialChops
        )
        startPlaybackThread()
    }

    private fun wakeAudioThread() {
        playbackLock.withLock {
            playbackCondition.signalAll()
        }
    }

    private fun getEffectivePlayhead(sampleCount: Int): Double {
        if (sampleCount <= 0) return 0.0
        val seekBits = pendingSeekBits.get()
        val base = if (seekBits != NO_PENDING_SEEK) Double.fromBits(seekBits) else currentPlayheadPos
        val jog = pendingJogDelta.get()
        return (base + jog).coerceIn(0.0, (sampleCount - 1).toDouble())
    }

    private fun startPlaybackThread() {
        val loadedSamples = samples
        val sr = sampleRate
        if (loadedSamples.size < 2) return
        isRunning = true

        val minBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(1024)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        audioTrack = track

        audioThread = thread(start = true, name = "DeckAudioThread") {
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            }

            val bufferSize = AUDIO_BUFFER_SAMPLES
            val outBuffer = ShortArray(bufferSize)
            val uiSamplesPerTick = (sr / 60).coerceAtLeast(bufferSize)
            var samplesSinceUiUpdate = 0
            var trackPlaying = false
            var localPos = currentPlayheadPos
            var fadeInRemaining = 0

            while (isRunning) {
                if (!isPlaying) {
                    if (trackPlaying) {
                        runCatching {
                            track.pause()
                            track.flush()
                        }
                        trackPlaying = false
                    }
                    playbackLock.withLock {
                        while (isRunning && !isPlaying) {
                            try {
                                playbackCondition.await()
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                    continue
                }

                val localSamples = samples
                val sampleCount = localSamples.size
                if (sampleCount < 2) {
                    isPlaying = false
                    continue
                }

                if (!trackPlaying) {
                    runCatching { track.play() }
                    trackPlaying = true
                    localPos = currentPlayheadPos
                    fadeInRemaining = FADE_IN_SAMPLES
                }

                // Consume any pending seek / jog commands once per buffer
                val seekBits = pendingSeekBits.getAndSet(NO_PENDING_SEEK)
                if (seekBits != NO_PENDING_SEEK) {
                    localPos = Double.fromBits(seekBits).coerceIn(0.0, (sampleCount - 1).toDouble())
                    isolator?.reset()
                    fadeInRemaining = FADE_IN_SAMPLES
                }
                val jog = pendingJogDelta.getAndSet(0)
                if (jog != 0) {
                    localPos = (localPos + jog).coerceIn(0.0, (sampleCount - 1).toDouble())
                }

                // Snapshot all volatile parameters once per buffer (zero barriers in inner loop)
                val iso = isolator
                val lGain = iso?.effectiveLowGain() ?: 1f
                val mGain = iso?.effectiveMidGain() ?: 1f
                val hGain = iso?.effectiveHighGain() ?: 1f
                val step = pitchRate.toDouble()
                val effectiveVol = masterVolume * crossfaderGain
                val localLoopEnabled = loopEnabled
                val localLoopStart = loopStart
                val localLoopEnd = loopEnd
                val hasValidLoop = localLoopEnabled && localLoopEnd > localLoopStart
                val localStopAt = sliceStopSample
                val maxSafeIdx = sampleCount - 2

                var stoppedMidBuffer = false
                var stopPosition = 0

                for (i in 0 until bufferSize) {
                    var idx = localPos.toInt()
                    if (idx >= sampleCount - 1) {
                        if (hasValidLoop) {
                            localPos = localLoopStart.toDouble()
                            idx = localLoopStart
                            fadeInRemaining = FADE_IN_SAMPLES
                        } else {
                            isPlaying = false
                            localPos = 0.0
                            outBuffer.fill(0, i, bufferSize)
                            stoppedMidBuffer = true
                            stopPosition = 0
                            break
                        }
                    }

                    if (localStopAt != NO_SLICE_STOP && idx >= localStopAt) {
                        isPlaying = false
                        sliceStopSample = NO_SLICE_STOP
                        outBuffer.fill(0, i, bufferSize)
                        stoppedMidBuffer = true
                        stopPosition = idx
                        break
                    }

                    if (hasValidLoop && idx >= localLoopEnd) {
                        val overshoot = (localPos - localLoopEnd).coerceIn(0.0, 1.0)
                        localPos = localLoopStart.toDouble() + overshoot
                        idx = localPos.toInt()
                    }

                    val safeIdx = when {
                        idx < 0 -> 0
                        idx > maxSafeIdx -> maxSafeIdx
                        else -> idx
                    }
                    val frac = (localPos - safeIdx).toFloat()
                    val s0 = localSamples[safeIdx] * INV_32768
                    val s1 = localSamples[safeIdx + 1] * INV_32768
                    val interpolated = s0 + (s1 - s0) * frac

                    var processed = if (iso != null) {
                        iso.processSample(interpolated, lGain, mGain, hGain) * effectiveVol
                    } else {
                        interpolated * effectiveVol
                    }

                    if (fadeInRemaining > 0) {
                        val ramp = (FADE_IN_SAMPLES - fadeInRemaining + 1) * INV_FADE_IN_SAMPLES
                        processed *= ramp
                        fadeInRemaining--
                    }

                    val clamped = when {
                        processed > 1f -> 1f
                        processed < -1f -> -1f
                        else -> processed
                    }
                    outBuffer[i] = (clamped * 32767f).toInt().toShort()

                    localPos += step
                }

                iso?.flushDenormals()
                currentPlayheadPos = localPos

                val written = track.write(outBuffer, 0, bufferSize)
                if (written < 0 && !isRunning) break

                if (stoppedMidBuffer) {
                    _positionSamples.value = stopPosition
                    _state.update { it.copy(isPlaying = false, activePadIndex = null) }
                    samplesSinceUiUpdate = 0
                } else {
                    samplesSinceUiUpdate += bufferSize
                    if (samplesSinceUiUpdate >= uiSamplesPerTick) {
                        samplesSinceUiUpdate = 0
                        _positionSamples.value = localPos.toInt().coerceIn(0, sampleCount)
                    }
                }
            }

            if (trackPlaying) {
                runCatching {
                    track.pause()
                    track.flush()
                }
            }
        }
    }

    fun togglePlayPause() {
        if (samples.size < 2) return
        sliceStopSample = NO_SLICE_STOP
        val next = !isPlaying
        isPlaying = next
        _state.update { it.copy(isPlaying = next, activePadIndex = if (next) it.activePadIndex else null) }
        if (next) wakeAudioThread()
    }

    fun play() {
        if (samples.size < 2) return
        sliceStopSample = NO_SLICE_STOP
        isPlaying = true
        _state.update { it.copy(isPlaying = true) }
        wakeAudioThread()
    }

    fun pause() {
        isPlaying = false
        _state.update { it.copy(isPlaying = false, activePadIndex = null) }
    }

    fun cue() {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val cuePos = _state.value.cueSample.coerceIn(0, sampleCount - 1)
        if (isPlaying) {
            isPlaying = false
            pendingJogDelta.set(0)
            pendingSeekBits.set(cuePos.toDouble().toRawBits())
            currentPlayheadPos = cuePos.toDouble()
            _positionSamples.value = cuePos
            _state.update { it.copy(isPlaying = false, activePadIndex = null) }
        } else {
            val current = getEffectivePlayhead(sampleCount).toInt().coerceIn(0, sampleCount - 1)
            _state.update { it.copy(cueSample = current) }
        }
    }

    fun seekToFraction(fraction: Float) {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val target = (fraction.coerceIn(0f, 1f) * sampleCount).toInt().coerceIn(0, sampleCount - 1)
        pendingJogDelta.set(0)
        pendingSeekBits.set(target.toDouble().toRawBits())
        if (!isPlaying) {
            currentPlayheadPos = target.toDouble()
        }
        _positionSamples.value = target
    }

    fun jogScratch(deltaSamples: Int) {
        val sampleCount = samples.size
        if (sampleCount < 2 || deltaSamples == 0) return
        if (isPlaying) {
            pendingJogDelta.addAndGet(deltaSamples)
            val displayPos = getEffectivePlayhead(sampleCount).toInt().coerceIn(0, sampleCount - 1)
            _positionSamples.value = displayPos
        } else {
            val target = (getEffectivePlayhead(sampleCount) + deltaSamples)
                .toInt()
                .coerceIn(0, sampleCount - 1)
            pendingJogDelta.set(0)
            pendingSeekBits.set(target.toDouble().toRawBits())
            currentPlayheadPos = target.toDouble()
            _positionSamples.value = target
        }
    }

    fun setPitchRate(rate: Float) {
        val clamped = rate.coerceIn(0.84f, 1.16f)
        pitchRate = clamped
        _state.update { it.copy(pitchRate = clamped) }
    }

    fun setMasterVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        masterVolume = clamped
        _state.update { it.copy(masterVolume = clamped) }
    }

    fun setCrossfaderGain(gain: Float) {
        crossfaderGain = gain.coerceIn(0f, 1f)
    }

    fun setLowGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.lowGain = g
        _state.update { it.copy(lowGain = g) }
    }

    fun setMidGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.midGain = g
        _state.update { it.copy(midGain = g) }
    }

    fun setHighGain(gain: Float) {
        val g = gain.coerceIn(0f, 1.5f)
        isolator?.highGain = g
        _state.update { it.copy(highGain = g) }
    }

    fun toggleLowKill() {
        _state.update {
            val next = !it.lowKill
            isolator?.lowKill = next
            it.copy(lowKill = next)
        }
    }

    fun toggleMidKill() {
        _state.update {
            val next = !it.midKill
            isolator?.midKill = next
            it.copy(midKill = next)
        }
    }

    fun toggleHighKill() {
        _state.update {
            val next = !it.highKill
            isolator?.highKill = next
            it.copy(highKill = next)
        }
    }

    fun setLoopIn() {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val start = getEffectivePlayhead(sampleCount).toInt().coerceIn(0, sampleCount - 1)
        loopStart = start
        var end = loopEnd
        if (end <= start) {
            end = (start + sampleRate * 2).coerceAtMost(sampleCount)
            loopEnd = end
        }
        _state.update { it.copy(loopStartSample = start, loopEndSample = end) }
    }

    fun setLoopOut() {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val out = getEffectivePlayhead(sampleCount).toInt().coerceIn(0, sampleCount)
        if (out > loopStart) {
            loopEnd = out
            loopEnabled = true
            _state.update { it.copy(loopEndSample = out, loopEnabled = true) }
        }
    }

    fun toggleLoop() {
        if (samples.size < 2) return
        val next = !loopEnabled
        loopEnabled = next
        _state.update { it.copy(loopEnabled = next) }
    }

    fun toggleGateMode() {
        _state.update { it.copy(gateMode = !it.gateMode) }
    }

    fun autoChopEqual(count: Int = 8) {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        _state.update { it.copy(chops = buildEqualChops(sampleCount, count)) }
    }

    /**
     * Allocation-free primitive transient detection using O(W * count) top-K selection.
     * Safe to run on Dispatchers.Default.
     */
    fun autoChopTransients(count: Int = 8) {
        val localSamples = samples
        val sampleCount = localSamples.size
        val sr = sampleRate
        if (sampleCount < 2 || count <= 0) return

        val windowSize = (sr * 0.05f).toInt().coerceAtLeast(256)
        val numWindows = sampleCount / windowSize
        val energies = LongArray(numWindows)

        var w = 0
        var offset = 0
        while (w < numWindows) {
            var sum = 0L
            val end = offset + windowSize
            var j = offset
            while (j < end) {
                val s = localSamples[j].toInt()
                sum += if (s < 0) -s else s
                j++
            }
            energies[w] = sum
            offset = end
            w++
        }

        val minSpacing = (sr * 0.25f).toInt()
        val selected = IntArray(count)
        var selectedCount = 0
        selected[selectedCount++] = 0

        while (selectedCount < count) {
            var bestWindow = -1
            var bestEnergy = -1L
            for (wi in 0 until numWindows) {
                val e = energies[wi]
                if (e <= bestEnergy) continue
                val pos = wi * windowSize
                var tooClose = false
                for (si in 0 until selectedCount) {
                    if (abs(selected[si] - pos) < minSpacing) {
                        tooClose = true
                        break
                    }
                }
                if (!tooClose) {
                    bestEnergy = e
                    bestWindow = wi
                }
            }
            if (bestWindow < 0) break
            selected[selectedCount++] = bestWindow * windowSize
            energies[bestWindow] = -1L
        }

        while (selectedCount < count) {
            selected[selectedCount] = ((sampleCount.toLong() * selectedCount) / count).toInt()
            selectedCount++
        }
        selected.sort()

        val chops = List(count) { idx ->
            val start = selected[idx]
            val end = if (idx < count - 1) selected[idx + 1] else sampleCount
            ChopSlice(index = idx, startSample = start, endSample = end)
        }
        _state.update { it.copy(chops = chops) }
    }

    fun setChopAtPlayhead(padIndex: Int) {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val pos = getEffectivePlayhead(sampleCount).toInt().coerceIn(0, sampleCount - 1)
        _state.update { current ->
            if (padIndex !in current.chops.indices) return@update current
            val updated = current.chops.toMutableList()
            val old = updated[padIndex]
            val end = if (old.endSample > pos) old.endSample else sampleCount
            updated[padIndex] = old.copy(startSample = pos, endSample = end)
            current.copy(chops = updated)
        }
    }

    fun triggerPad(padIndex: Int) {
        val sampleCount = samples.size
        if (sampleCount < 2) return
        val snapshot = _state.value
        if (padIndex !in snapshot.chops.indices) return
        val chop = snapshot.chops[padIndex]
        val start = chop.startSample.coerceIn(0, sampleCount - 1)

        pendingJogDelta.set(0)
        pendingSeekBits.set(start.toDouble().toRawBits())
        sliceStopSample = if (snapshot.gateMode) chop.endSample else NO_SLICE_STOP
        isPlaying = true
        _positionSamples.value = start
        _state.update { it.copy(isPlaying = true, activePadIndex = padIndex) }
        wakeAudioThread()
    }

    private fun buildEqualChops(sampleCount: Int, count: Int): List<ChopSlice> {
        if (sampleCount <= 0 || count <= 0) return emptyList()
        return List(count) { idx ->
            val start = ((idx.toLong() * sampleCount) / count).toInt()
            val end = if (idx == count - 1) sampleCount else (((idx + 1).toLong() * sampleCount) / count).toInt()
            ChopSlice(index = idx, startSample = start, endSample = end)
        }
    }

    /**
     * Streams a chop slice to a 16-bit PCM WAV file using a fixed 16KB buffer
     * so large slices never spike heap usage. Must be called off the main thread.
     */
    fun exportChopToWav(context: Context, padIndex: Int, outputUri: Uri): Boolean {
        val localSamples = samples
        val sr = sampleRate
        val chops = _state.value.chops
        if (localSamples.isEmpty() || padIndex !in chops.indices) return false
        val chop = chops[padIndex]
        val start = chop.startSample.coerceIn(0, localSamples.size)
        val end = chop.endSample.coerceIn(start, localSamples.size)
        val sliceCount = end - start
        if (sliceCount <= 0) return false

        return try {
            val stream = context.contentResolver.openOutputStream(outputUri) ?: return false
            stream.use { os ->
                writeWavHeader(os, sliceCount * 2, sr, 1, 16)
                val chunkSamples = 8192 // 16KB fixed buffer
                val chunkBytes = ByteArray(chunkSamples * 2)
                var pos = start
                while (pos < end) {
                    val count = minOf(chunkSamples, end - pos)
                    var bi = 0
                    for (k in 0 until count) {
                        val s = localSamples[pos + k].toInt()
                        chunkBytes[bi++] = (s and 0xFF).toByte()
                        chunkBytes[bi++] = ((s ushr 8) and 0xFF).toByte()
                    }
                    os.write(chunkBytes, 0, count * 2)
                    pos += count
                }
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
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // Subchunk1Size
        header.putShort(1.toShort()) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * bitsPerSample / 8).toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(totalAudioLen)
        out.write(header.array())
    }

    private fun stopPlaybackThread() {
        isRunning = false
        isPlaying = false
        wakeAudioThread()
        val track = audioTrack
        runCatching {
            track?.pause()
            track?.flush()
        }
        audioThread?.join(300)
        audioThread = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
        audioTrack = null
    }

    fun release() = synchronized(lifecycleLock) {
        stopPlaybackThread()
    }

    private companion object {
        const val AUDIO_BUFFER_SAMPLES = 256
        const val FADE_IN_SAMPLES = 64
        const val INV_FADE_IN_SAMPLES = 1f / FADE_IN_SAMPLES
        const val INV_32768 = 1f / 32768f
        const val NO_SLICE_STOP = -1
        val NO_PENDING_SEEK: Long = Double.NaN.toRawBits()
    }
}
