package com.deckchop.app.audio

import kotlin.math.PI
import kotlin.math.tan

/**
 * Real-time 3-band stem/frequency isolator (Low / Mid / High)
 * using cascaded first-order/second-order crossover filters.
 */
class ThreeBandIsolator(sampleRate: Int) {
    private var lowPassState1 = 0f
    private var lowPassState2 = 0f
    private var highPassState1 = 0f
    private var highPassState2 = 0f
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
        val dt = 1f / sampleRate.toFloat()
        val rcLow = 1f / (2f * PI.toFloat() * 250f)
        lowAlpha = dt / (rcLow + dt)

        val rcHigh = 1f / (2f * PI.toFloat() * 3500f)
        highAlpha = rcHigh / (rcHigh + dt)
    }

    fun processSample(input: Float): Float {
        // Low band (< 250 Hz)
        lowPassState1 += lowAlpha * (input - lowPassState1)
        lowPassState2 += lowAlpha * (lowPassState1 - lowPassState2)
        val low = lowPassState2

        // High band (> 3500 Hz)
        val hp1 = highAlpha * (highPassState1 + input - prevInputForHigh)
        prevInputForHigh = input
        highPassState1 = hp1
        highPassState2 += (1f - highAlpha) * (hp1 - highPassState2)
        val high = hp1

        // Mid band (remaining)
        val mid = input - low - high

        val l = if (lowKill) 0f else low * lowGain
        val m = if (midKill) 0f else mid * midGain
        val h = if (highKill) 0f else high * highGain

        return (l + m + h).coerceIn(-1f, 1f)
    }

    fun reset() {
        lowPassState1 = 0f
        lowPassState2 = 0f
        highPassState1 = 0f
        highPassState2 = 0f
        prevInputForHigh = 0f
    }
}
