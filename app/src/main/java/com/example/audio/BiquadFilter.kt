package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * RBJ Audio EQ Cookbook Peaking EQ Biquad Filter (Stereo).
 * Operates in Double precision internally to prevent low-frequency quantization noise
 * on high-resolution (96kHz / 192kHz) streams.
 */
class StereoPeakingBiquad(
    val centerFreqHz: Float,
    private val qFactor: Double = 1.41
) {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    // Stereo filter state (Direct Form I transposed)
    private var z1L = 0.0
    private var z2L = 0.0
    private var z1R = 0.0
    private var z2R = 0.0

    private var currentSampleRate = 48000
    private var currentGainDb = 0f

    fun configure(sampleRateHz: Int, gainDb: Float) {
        if (sampleRateHz == currentSampleRate && gainDb == currentGainDb) return
        currentSampleRate = sampleRateHz.coerceAtLeast(8000)
        currentGainDb = gainDb.coerceIn(-12f, 12f)

        // Bypass flat band cleanly
        if (kotlin.math.abs(currentGainDb) < 0.05f || centerFreqHz >= currentSampleRate * 0.48f) {
            b0 = 1.0
            b1 = 0.0
            b2 = 0.0
            a1 = 0.0
            a2 = 0.0
            return
        }

        val a = 10.0.pow(currentGainDb / 40.0)
        val omega = 2.0 * PI * centerFreqHz.toDouble() / currentSampleRate.toDouble()
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2.0 * qFactor)

        val a0 = 1.0 + alpha / a
        b0 = (1.0 + alpha * a) / a0
        b1 = (-2.0 * cs) / a0
        b2 = (1.0 - alpha * a) / a0
        a1 = (-2.0 * cs) / a0
        a2 = (1.0 - alpha / a) / a0
    }

    fun reset() {
        z1L = 0.0
        z2L = 0.0
        z1R = 0.0
        z2R = 0.0
    }

    fun processLeft(input: Float): Float {
        val x = input.toDouble()
        val y = b0 * x + z1L
        z1L = b1 * x - a1 * y + z2L
        z2L = b2 * x - a2 * y
        return y.toFloat()
    }

    fun processRight(input: Float): Float {
        val x = input.toDouble()
        val y = b0 * x + z1R
        z1R = b1 * x - a1 * y + z2R
        z2R = b2 * x - a2 * y
        return y.toFloat()
    }

    /**
     * Exact frequency magnitude response in dB at [freqHz] for visualizing the EQ curve.
     */
    fun magnitudeDbAt(freqHz: Double, sampleRateHz: Int = currentSampleRate): Double {
        if (kotlin.math.abs(currentGainDb) < 0.05f) return 0.0
        val omega = 2.0 * PI * freqHz / sampleRateHz.coerceAtLeast(8000)
        val cosW = cos(omega)
        val cos2W = cos(2.0 * omega)
        val sinW = sin(omega)
        val sin2W = sin(2.0 * omega)

        val numReal = b0 + b1 * cosW + b2 * cos2W
        val numImag = -(b1 * sinW + b2 * sin2W)
        val denReal = 1.0 + a1 * cosW + a2 * cos2W
        val denImag = -(a1 * sinW + a2 * sin2W)

        val numMag2 = numReal * numReal + numImag * numImag
        val denMag2 = (denReal * denReal + denImag * denImag).coerceAtLeast(1e-18)
        return 10.0 * log10((numMag2 / denMag2).coerceAtLeast(1e-12))
    }

    companion object {
        val BAND_FREQUENCIES_HZ = listOf(
            31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
        )

        val BAND_LABELS = listOf(
            "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
        )

        fun computeCombinedCurveDb(
            bandGainsDb: List<Float>,
            frequenciesHz: List<Double>,
            sampleRateHz: Int = 48000
        ): List<Float> {
            val filters = BAND_FREQUENCIES_HZ.mapIndexed { idx, freq ->
                StereoPeakingBiquad(freq).apply {
                    configure(sampleRateHz, bandGainsDb.getOrElse(idx) { 0f })
                }
            }
            return frequenciesHz.map { f ->
                var totalDb = 0.0
                for (filter in filters) {
                    totalDb += filter.magnitudeDbAt(f, sampleRateHz)
                }
                totalDb.toFloat().coerceIn(-18f, 18f)
            }
        }
    }
}
