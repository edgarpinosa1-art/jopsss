package com.example.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tanh

data class DspSettings(
    val gainBoostDb: Float = 0f,
    val softLimiterEnabled: Boolean = true,
    val eqEnabled: Boolean = true,
    val bandGainsDb: List<Float> = List(10) { 0f }
)

data class DspMeterSnapshot(
    val peakLeftDb: Float = -60f,
    val peakRightDb: Float = -60f,
    val limiterActive: Boolean = false
)

/**
 * High-headroom float PCM DSP pipeline feeding Android's AudioTrack API.
 *
 * Signal flow:
 * Input PCM (-1..1) -> 10-Band Biquad EQ -> Overdrive Gain Boost (up to +18 dB / ~7.94x)
 * -> Soft-Knee Peak Limiter (tanh saturation above 0.80) -> AudioTrack Float/16-bit PCM.
 */
class AudioDspProcessor {
    private val filters = StereoPeakingBiquad.BAND_FREQUENCIES_HZ.map { StereoPeakingBiquad(it) }

    @Volatile
    private var settings = DspSettings()
    private var sampleRateHz = 48000

    fun updateSettings(newSettings: DspSettings) {
        settings = newSettings.copy(
            gainBoostDb = newSettings.gainBoostDb.coerceIn(0f, MAX_GAIN_BOOST_DB),
            bandGainsDb = List(10) { i ->
                newSettings.bandGainsDb.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
            }
        )
    }

    fun setSampleRate(rateHz: Int) {
        val safeRate = rateHz.coerceIn(8000, 192000)
        if (safeRate != sampleRateHz) {
            sampleRateHz = safeRate
            for (filter in filters) {
                filter.reset()
            }
        }
    }

    fun resetFilters() {
        for (filter in filters) {
            filter.reset()
        }
    }

    /**
     * Processes [interleavedStereo] in-place for [sampleCount] float samples (must be even).
     * Returns real-time peak dBFS and limiter engagement status.
     */
    fun processStereoInPlace(interleavedStereo: FloatArray, sampleCount: Int): DspMeterSnapshot {
        val activeSettings = settings
        val linearGain = 10.0.pow(activeSettings.gainBoostDb / 20.0).toFloat()
        val useEq = activeSettings.eqEnabled && activeSettings.bandGainsDb.any { abs(it) >= 0.05f }

        if (useEq) {
            for (i in filters.indices) {
                filters[i].configure(sampleRateHz, activeSettings.bandGainsDb[i])
            }
        }

        var maxL = 0f
        var maxR = 0f
        var limiterTriggered = false

        var i = 0
        val limit = sampleCount.coerceAtMost(interleavedStereo.size) - 1
        while (i < limit) {
            var left = interleavedStereo[i]
            var right = interleavedStereo[i + 1]

            if (useEq) {
                for (b in filters.indices) {
                    left = filters[b].processLeft(left)
                    right = filters[b].processRight(right)
                }
            }

            left *= linearGain
            right *= linearGain

            if (activeSettings.softLimiterEnabled) {
                if (abs(left) > LIMITER_THRESHOLD || abs(right) > LIMITER_THRESHOLD) {
                    limiterTriggered = true
                }
                left = softLimitSample(left)
                right = softLimitSample(right)
            } else {
                if (abs(left) > 1f || abs(right) > 1f) {
                    limiterTriggered = true
                }
                left = left.coerceIn(-1f, 1f)
                right = right.coerceIn(-1f, 1f)
            }

            interleavedStereo[i] = left
            interleavedStereo[i + 1] = right

            maxL = max(maxL, abs(left))
            maxR = max(maxR, abs(right))
            i += 2
        }

        return DspMeterSnapshot(
            peakLeftDb = amplitudeToDb(maxL),
            peakRightDb = amplitudeToDb(maxR),
            limiterActive = limiterTriggered
        )
    }

    companion object {
        const val MAX_GAIN_BOOST_DB = 18f
        private const val LIMITER_THRESHOLD = 0.80f
        private const val LIMITER_HEADROOM = 0.195f // Max ceiling = 0.995f

        /**
         * Smooth tanh soft-knee saturation above [LIMITER_THRESHOLD] so boosted tracks
         * stay punchy and loud without harsh digital square-wave clipping.
         */
        fun softLimitSample(x: Float): Float {
            val absX = abs(x)
            if (absX <= LIMITER_THRESHOLD) return x
            val sign = if (x >= 0f) 1f else -1f
            val excess = (absX - LIMITER_THRESHOLD) / LIMITER_HEADROOM
            val shaped = LIMITER_THRESHOLD + LIMITER_HEADROOM * tanh(excess.toDouble()).toFloat()
            return sign * shaped.coerceAtMost(0.995f)
        }

        fun amplitudeToDb(amplitude: Float): Float {
            if (amplitude <= 1e-4f) return -60f
            return (20f * log10(amplitude)).coerceIn(-60f, 0f)
        }
    }
}
