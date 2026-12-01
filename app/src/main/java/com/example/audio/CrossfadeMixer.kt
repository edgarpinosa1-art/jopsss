package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Equal-power crossfade and linear stereo PCM resampler for seamless transitions
 * between tracks of potentially different sample rates.
 */
object CrossfadeMixer {

    /**
     * Computes equal-power crossfade gains for normalized progress [progress] in [0f, 1f].
     * Pair is (outgoingGain, incomingGain), preserving constant acoustic energy (gA^2 + gB^2 = 1).
     */
    fun equalPowerGains(progress: Float): Pair<Float, Float> {
        val t = progress.coerceIn(0f, 1f).toDouble()
        val angle = t * (PI / 2.0)
        return cos(angle).toFloat() to sin(angle).toFloat()
    }

    /**
     * Mixes [outgoing] and [incoming] stereo interleaved buffers in-place into [outgoing].
     */
    fun mixEqualPowerInPlace(
        outgoing: FloatArray,
        incoming: FloatArray,
        sampleCount: Int,
        startProgress: Float,
        endProgress: Float
    ) {
        val frames = sampleCount / 2
        if (frames <= 0) return
        val step = (endProgress - startProgress) / frames.toFloat()

        for (frame in 0 until frames) {
            val t = (startProgress + step * frame).coerceIn(0f, 1f)
            val (gOut, gIn) = equalPowerGains(t)
            val idx = frame * 2
            outgoing[idx] = outgoing[idx] * gOut + incoming[idx] * gIn
            outgoing[idx + 1] = outgoing[idx + 1] * gOut + incoming[idx + 1] * gIn
        }
    }

    /**
     * Linearly resamples interleaved stereo [input] from [srcRateHz] to [dstRateHz]
     * producing [dstFrames] stereo frames (2 * dstFrames floats).
     */
    fun resampleStereo(
        input: FloatArray,
        srcFrames: Int,
        srcRateHz: Int,
        dstRateHz: Int
    ): FloatArray {
        if (srcFrames <= 0 || srcRateHz <= 0 || dstRateHz <= 0) return FloatArray(0)
        if (srcRateHz == dstRateHz) return input.copyOf(srcFrames * 2)

        val ratio = dstRateHz.toDouble() / srcRateHz.toDouble()
        val dstFrames = (srcFrames * ratio).toInt().coerceAtLeast(1)
        val output = FloatArray(dstFrames * 2)
        val invRatio = srcRateHz.toDouble() / dstRateHz.toDouble()

        for (dstFrame in 0 until dstFrames) {
            val srcPos = dstFrame * invRatio
            val idx0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
            val frac = (srcPos - idx0).toFloat()

            val s0L = input[idx0 * 2]
            val s0R = input[idx0 * 2 + 1]
            val s1L = input[idx1 * 2]
            val s1R = input[idx1 * 2 + 1]

            output[dstFrame * 2] = s0L + (s1L - s0L) * frac
            output[dstFrame * 2 + 1] = s0R + (s1R - s0R) * frac
        }
        return output
    }
}
