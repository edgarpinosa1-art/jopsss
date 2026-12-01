package com.example

import com.example.audio.AudioDspProcessor
import com.example.audio.CrossfadeMixer
import com.example.audio.DspSettings
import com.example.audio.StereoPeakingBiquad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioDspEngineTest {

    @Test
    fun overdriveGainBoostAmplifiesSignalBeyondUnityAndSoftLimiterPreventsClipping() {
        val processor = AudioDspProcessor()
        processor.setSampleRate(48000)
        processor.updateSettings(
            DspSettings(
                gainBoostDb = 18f, // ~7.94x boost
                softLimiterEnabled = true,
                eqEnabled = false
            )
        )

        // Quiet signal 0.05f boosted +18dB -> ~0.397f (loud, clean, unclipped)
        val quietBuffer = floatArrayOf(0.05f, -0.05f, 0.05f, -0.05f)
        val quietMeter = processor.processStereoInPlace(quietBuffer, quietBuffer.size)
        assertTrue(quietBuffer[0] > 0.35f)
        assertFalse(quietMeter.limiterActive)

        // Hot signal 0.50f boosted +18dB -> ~3.97f -> soft limiter must cap below 1.0f
        val hotBuffer = floatArrayOf(0.50f, -0.50f, 0.50f, -0.50f)
        val hotMeter = processor.processStereoInPlace(hotBuffer, hotBuffer.size)
        assertTrue(hotMeter.limiterActive)
        assertTrue(abs(hotBuffer[0]) <= 0.996f)
        assertTrue(abs(hotBuffer[1]) <= 0.996f)
    }

    @Test
    fun biquadEqualizerShapesTargetBandAndReportsPositiveCurveResponse() {
        val bands = listOf(8f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -6f)
        val curve = StereoPeakingBiquad.computeCombinedCurveDb(
            bandGainsDb = bands,
            frequenciesHz = listOf(31.0, 1000.0, 16000.0),
            sampleRateHz = 48000
        )

        assertTrue("31Hz bass boost should be positive", curve[0] > 6.5f)
        assertTrue("1kHz midrange should remain near 0dB", abs(curve[1]) < 0.8f)
        assertTrue("16kHz treble cut should be negative", curve[2] < -4.5f)
    }

    @Test
    fun crossfadeMixerConservesEqualPowerAndResamplesAccurately() {
        val (gOutMid, gInMid) = CrossfadeMixer.equalPowerGains(0.5f)
        val totalPower = gOutMid * gOutMid + gInMid * gInMid
        assertEquals(1.0f, totalPower, 0.001f)

        val outgoing = FloatArray(20) { 1.0f }
        val incoming = FloatArray(20) { 0.0f }
        CrossfadeMixer.mixEqualPowerInPlace(
            outgoing = outgoing,
            incoming = incoming,
            sampleCount = 20,
            startProgress = 0f,
            endProgress = 1f
        )
        assertEquals(1.0f, outgoing[0], 0.01f)
        assertTrue(outgoing[18] < 0.2f)

        // Resample 44.1kHz -> 88.2kHz (exact 2x frame count)
        val src = floatArrayOf(0f, 0f, 1f, -1f, 0f, 0f)
        val dst = CrossfadeMixer.resampleStereo(src, srcFrames = 3, srcRateHz = 44100, dstRateHz = 88200)
        assertEquals(12, dst.size)
    }
}
