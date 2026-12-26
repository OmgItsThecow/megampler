package com.deckchop.app.audio

import kotlin.math.PI
import kotlin.math.abs

/**
 * Real-time 3-band stem/frequency isolator (Low / Mid / High)
 * using cascaded crossover filters.
 */
class ThreeBandIsolator(sampleRate: Int) {
    private var lowPassState1 = 0f
    private var lowPassState2 = 0f
    private var highPassState1 = 0f
    private var prevInputForHigh = 0f

    private val lowAlpha: Float
    private val highAlpha: Float

    @Volatile var lowGain: Float = 1.0f
    @Volatile var midGain: Float = 1.0f
    @Volatile var highGain: Float = 1.0f

    @Volatile var lowKill: Boolean = false
    @Volatile var midKill: Boolean = false
    @Volatile var highKill: Boolean = false

    init {
        val dt = 1f / sampleRate.coerceAtLeast(1).toFloat()
        val rcLow = 1f / (2f * PI.toFloat() * 250f)
        lowAlpha = dt / (rcLow + dt)

        val rcHigh = 1f / (2f * PI.toFloat() * 3500f)
        highAlpha = rcHigh / (rcHigh + dt)
    }

    fun effectiveLowGain(): Float = if (lowKill) 0f else lowGain
    fun effectiveMidGain(): Float = if (midKill) 0f else midGain
    fun effectiveHighGain(): Float = if (highKill) 0f else highGain

    /**
     * Hot-path sample processor using pre-snapshotted per-buffer gains
     * (zero volatile reads and zero kill branches per sample).
     */
    fun processSample(input: Float, lGain: Float, mGain: Float, hGain: Float): Float {
        // Low band (< 250 Hz)
        val lp1 = lowPassState1 + lowAlpha * (input - lowPassState1)
        val lp2 = lowPassState2 + lowAlpha * (lp1 - lowPassState2)
        lowPassState1 = lp1
        lowPassState2 = lp2

        // High band (> 3500 Hz)
        val high = highAlpha * (highPassState1 + input - prevInputForHigh)
        prevInputForHigh = input
        highPassState1 = high

        // Mid band (complementary remainder)
        val mid = input - lp2 - high

        return (lp2 * lGain + mid * mGain + high * hGain).coerceIn(-1f, 1f)
    }

    fun processSample(input: Float): Float =
        processSample(input, effectiveLowGain(), effectiveMidGain(), effectiveHighGain())

    /**
     * Flush subnormal floating-point states once per audio buffer to avoid
     * denormal CPU stalls during quiet passages.
     */
    fun flushDenormals() {
        if (abs(lowPassState1) < DENORMAL_THRESHOLD) lowPassState1 = 0f
        if (abs(lowPassState2) < DENORMAL_THRESHOLD) lowPassState2 = 0f
        if (abs(highPassState1) < DENORMAL_THRESHOLD) highPassState1 = 0f
        if (abs(prevInputForHigh) < DENORMAL_THRESHOLD) prevInputForHigh = 0f
    }

    fun reset() {
        lowPassState1 = 0f
        lowPassState2 = 0f
        highPassState1 = 0f
        prevInputForHigh = 0f
    }

    private companion object {
        const val DENORMAL_THRESHOLD = 1e-18f
    }
}
