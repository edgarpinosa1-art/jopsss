package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import com.example.data.local.TrackEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

data class PlaybackTelemetry(
    val currentTrack: TrackEntity? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val peakLeftDb: Float = -60f,
    val peakRightDb: Float = -60f,
    val limiterActive: Boolean = false,
    val isCrossfading: Boolean = false,
    val outputSampleRateHz: Int = 48000,
    val outputEncodingLabel: String = "32-bit Float PCM",
    val errorMessage: String? = null
)

/**
 * Dedicated high-priority AudioTrack PCM engine supporting:
 * - Overdrive Gain Boost (+18 dB) & Soft-Knee Limiter via [AudioDspProcessor]
 * - 10-band Biquad Equalizer
 * - Native Hi-Res sample rate streaming (up to 192kHz) with Float PCM / 16-bit fallback
 * - Dual-decoder Gapless Playback & Equal-Power Crossfade transitions
 */
class AudioTrackPlayerEngine(
    private val context: Context
) {
    private sealed interface Command {
        data class LoadAndPlay(val track: TrackEntity, val startPaused: Boolean = false) : Command
        data object Pause : Command
        data object Resume : Command
        data object Stop : Command
        data class Seek(val positionMs: Long) : Command
        data object InvalidateNextPreload : Command
    }

    private val dspProcessor = AudioDspProcessor()
    private val commandQueue = ConcurrentLinkedQueue<Command>()
    private val running = AtomicBoolean(true)
    private val wakeLock = Object()

    @Volatile
    var crossfadeSeconds: Int = 0

    @Volatile
    var nextTrackResolver: ((currentTrack: TrackEntity) -> TrackEntity?)? = null

    @Volatile
    var onTrackAutoAdvanced: ((newTrack: TrackEntity) -> Unit)? = null

    @Volatile
    var onPlaybackCompleted: (() -> Unit)? = null

    private val _telemetry = MutableStateFlow(PlaybackTelemetry())
    val telemetry: StateFlow<PlaybackTelemetry> = _telemetry.asStateFlow()

    private var workerThread: Thread? = null

    init {
        startWorker()
    }

    fun updateDspSettings(settings: DspSettings) {
        dspProcessor.updateSettings(settings)
    }

    fun play(track: TrackEntity) {
        commandQueue.add(Command.LoadAndPlay(track, startPaused = false))
        wakeWorker()
    }

    fun pause() {
        commandQueue.add(Command.Pause)
        wakeWorker()
    }

    fun resume() {
        commandQueue.add(Command.Resume)
        wakeWorker()
    }

    fun stop() {
        commandQueue.add(Command.Stop)
        wakeWorker()
    }

    fun seekTo(positionMs: Long) {
        commandQueue.add(Command.Seek(positionMs))
        wakeWorker()
    }

    fun invalidatePreloadedNext() {
        commandQueue.add(Command.InvalidateNextPreload)
        wakeWorker()
    }

    fun release() {
        running.set(false)
        wakeWorker()
        runCatching { workerThread?.join(500L) }
    }

    private fun wakeWorker() {
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    private fun startWorker() {
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            runAudioLoop()
        }, "AmpWave-AudioTrackEngine").apply {
            isDaemon = true
            start()
        }
    }

    private fun runAudioLoop() {
        var currentTrack: TrackEntity? = null
        var currentDecoder: StreamingAudioDecoder? = null
        var nextTrackCandidate: TrackEntity? = null
        var nextDecoder: StreamingAudioDecoder? = null
        var nextPreloadAttemptedForId: Long? = null

        var audioTrack: AudioTrack? = null
        var activeSampleRate = 48000
        var activeFloatMode = true
        var isPlaying = false
        var crossfadingActive = false
        var lastTelemetryAt = 0L

        val chunkStereoSamples = CHUNK_FRAMES * 2
        val mixBuffer = FloatArray(chunkStereoSamples)
        var shortFallbackBuffer = ShortArray(chunkStereoSamples)

        fun closeNextDecoder() {
            nextDecoder?.close()
            nextDecoder = null
            nextTrackCandidate = null
        }

        fun closeAllDecoders() {
            currentDecoder?.close()
            currentDecoder = null
            closeNextDecoder()
            nextPreloadAttemptedForId = null
            crossfadingActive = false
        }

        fun releaseAudioTrack() {
            runCatching {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.release()
            }
            audioTrack = null
        }

        fun ensureAudioTrack(sampleRateHz: Int): AudioTrack? {
            val safeRate = sampleRateHz.coerceIn(8000, 192000)
            if (audioTrack != null && activeSampleRate == safeRate) {
                return audioTrack
            }

            releaseAudioTrack()
            activeSampleRate = safeRate
            dspProcessor.setSampleRate(safeRate)

            // Prefer 32-bit Float PCM on AudioTrack for maximum headroom beyond system equalizer
            val floatTrack = createAudioTrack(safeRate, useFloat = true)
            if (floatTrack != null) {
                audioTrack = floatTrack
                activeFloatMode = true
                return floatTrack
            }

            val pcm16Track = createAudioTrack(safeRate, useFloat = false)
            if (pcm16Track != null) {
                audioTrack = pcm16Track
                activeFloatMode = false
                return pcm16Track
            }

            return null
        }

        while (running.get()) {
            // Drain pending commands first
            var cmd = commandQueue.poll()
            while (cmd != null) {
                when (cmd) {
                    is Command.LoadAndPlay -> {
                        closeAllDecoders()
                        currentTrack = cmd.track
                        val opened = runCatching {
                            StreamingAudioDecoder(context, Uri.parse(cmd.track.uriString))
                        }
                        if (opened.isSuccess) {
                            currentDecoder = opened.getOrNull()
                            val trackRate = currentDecoder?.sampleRateHz ?: cmd.track.sampleRateHz
                            val at = ensureAudioTrack(trackRate)
                            if (at != null) {
                                dspProcessor.resetFilters()
                                isPlaying = !cmd.startPaused
                                if (isPlaying) at.play() else at.pause()
                                _telemetry.value = PlaybackTelemetry(
                                    currentTrack = cmd.track,
                                    isPlaying = isPlaying,
                                    positionMs = 0L,
                                    durationMs = max(cmd.track.durationMs, currentDecoder?.durationMs ?: 0L),
                                    outputSampleRateHz = activeSampleRate,
                                    outputEncodingLabel = if (activeFloatMode) "32-bit Float PCM" else "16-bit PCM"
                                )
                            } else {
                                isPlaying = false
                                _telemetry.value = _telemetry.value.copy(
                                    currentTrack = cmd.track,
                                    isPlaying = false,
                                    errorMessage = "Unable to initialize AudioTrack for ${trackRate}Hz"
                                )
                            }
                        } else {
                            isPlaying = false
                            _telemetry.value = _telemetry.value.copy(
                                currentTrack = cmd.track,
                                isPlaying = false,
                                errorMessage = "Cannot open offline file: ${cmd.track.title}"
                            )
                        }
                    }

                    Command.Pause -> {
                        isPlaying = false
                        runCatching { audioTrack?.pause() }
                        _telemetry.value = _telemetry.value.copy(
                            isPlaying = false,
                            peakLeftDb = -60f,
                            peakRightDb = -60f,
                            limiterActive = false
                        )
                    }

                    Command.Resume -> {
                        if (currentDecoder != null) {
                            isPlaying = true
                            runCatching { audioTrack?.play() }
                            _telemetry.value = _telemetry.value.copy(isPlaying = true, errorMessage = null)
                        }
                    }

                    Command.Stop -> {
                        isPlaying = false
                        closeAllDecoders()
                        releaseAudioTrack()
                        currentTrack = null
                        _telemetry.value = PlaybackTelemetry()
                    }

                    is Command.Seek -> {
                        currentDecoder?.seekTo(cmd.positionMs)
                        closeNextDecoder()
                        nextPreloadAttemptedForId = null
                        crossfadingActive = false
                        runCatching {
                            audioTrack?.pause()
                            audioTrack?.flush()
                            if (isPlaying) audioTrack?.play()
                        }
                        _telemetry.value = _telemetry.value.copy(positionMs = cmd.positionMs)
                    }

                    Command.InvalidateNextPreload -> {
                        if (!crossfadingActive) {
                            closeNextDecoder()
                            nextPreloadAttemptedForId = null
                        }
                    }
                }
                cmd = commandQueue.poll()
            }

            val decoder = currentDecoder
            val track = currentTrack
            val at = audioTrack

            if (!isPlaying || decoder == null || track == null || at == null) {
                synchronized(wakeLock) {
                    if (commandQueue.isEmpty() && running.get()) {
                        wakeLock.wait(80L)
                    }
                }
                continue
            }

            // Compute remaining time to decide preloading and crossfading
            val totalDurationMs = max(track.durationMs, decoder.durationMs)
            val posMs = decoder.currentPositionMs.coerceAtLeast(0L)
            val remainingMs = if (totalDurationMs > 0L) (totalDurationMs - posMs).coerceAtLeast(0L) else Long.MAX_VALUE
            val crossfadeDurationMs = crossfadeSeconds.coerceIn(0, 12) * 1000L

            // Preload next track decoder ahead of transition (for both Gapless & Crossfade)
            val preloadWindowMs = crossfadeDurationMs + 3500L
            if (nextDecoder == null &&
                nextPreloadAttemptedForId != track.id &&
                remainingMs <= preloadWindowMs
            ) {
                nextPreloadAttemptedForId = track.id
                val candidate = nextTrackResolver?.invoke(track)
                if (candidate != null) {
                    nextTrackCandidate = candidate
                    nextDecoder = runCatching {
                        StreamingAudioDecoder(context, Uri.parse(candidate.uriString))
                    }.getOrNull()
                }
            }

            // Read next chunk from current decoder
            val samplesRead = decoder.readStereoFloatSamples(mixBuffer, chunkStereoSamples)

            if (samplesRead > 0) {
                // Apply equal-power crossfade if enabled and inside crossfade window
                val activeNextDecoder = nextDecoder
                if (crossfadeDurationMs > 0L &&
                    activeNextDecoder != null &&
                    totalDurationMs > crossfadeDurationMs + 1500L &&
                    remainingMs <= crossfadeDurationMs
                ) {
                    crossfadingActive = true
                    val framesOut = samplesRead / 2
                    val startProgress = (1f - remainingMs.toFloat() / crossfadeDurationMs.toFloat())
                        .coerceIn(0f, 1f)
                    val chunkDurationMs = (framesOut * 1000f) / activeSampleRate.toFloat()
                    val endRemainingMs = (remainingMs - chunkDurationMs).coerceAtLeast(0f)
                    val endProgress = (1f - endRemainingMs / crossfadeDurationMs.toFloat())
                        .coerceIn(startProgress, 1f)

                    val incomingSamples = pullResampledStereo(
                        decoder = activeNextDecoder,
                        targetFrames = framesOut,
                        targetRateHz = activeSampleRate
                    )
                    if (incomingSamples.size >= samplesRead) {
                        CrossfadeMixer.mixEqualPowerInPlace(
                            outgoing = mixBuffer,
                            incoming = incomingSamples,
                            sampleCount = samplesRead,
                            startProgress = startProgress,
                            endProgress = endProgress
                        )
                    }
                } else {
                    crossfadingActive = false
                }

                // Process DSP chain (10-band EQ -> Overdrive Gain Boost -> Soft-Knee Limiter)
                val meter = dspProcessor.processStereoInPlace(mixBuffer, samplesRead)

                // Write to AudioTrack
                if (activeFloatMode) {
                    at.write(mixBuffer, 0, samplesRead, AudioTrack.WRITE_BLOCKING)
                } else {
                    if (shortFallbackBuffer.size < samplesRead) {
                        shortFallbackBuffer = ShortArray(samplesRead)
                    }
                    for (i in 0 until samplesRead) {
                        shortFallbackBuffer[i] = (mixBuffer[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    }
                    at.write(shortFallbackBuffer, 0, samplesRead)
                }

                val now = System.currentTimeMillis()
                if (now - lastTelemetryAt >= 65L) {
                    lastTelemetryAt = now
                    _telemetry.value = PlaybackTelemetry(
                        currentTrack = track,
                        isPlaying = true,
                        positionMs = decoder.currentPositionMs.coerceAtLeast(0L),
                        durationMs = totalDurationMs,
                        peakLeftDb = meter.peakLeftDb,
                        peakRightDb = meter.peakRightDb,
                        limiterActive = meter.limiterActive,
                        isCrossfading = crossfadingActive,
                        outputSampleRateHz = activeSampleRate,
                        outputEncodingLabel = if (activeFloatMode) "32-bit Float PCM" else "16-bit PCM"
                    )
                }
            }

            // Handle End-Of-Stream for Gapless or Post-Crossfade promotion
            if (decoder.isOutputEos && samplesRead < chunkStereoSamples) {
                decoder.close()
                val promotedDecoder = nextDecoder
                val promotedTrack = nextTrackCandidate

                if (promotedDecoder != null && promotedTrack != null) {
                    currentDecoder = promotedDecoder
                    currentTrack = promotedTrack
                    nextDecoder = null
                    nextTrackCandidate = null
                    nextPreloadAttemptedForId = null
                    crossfadingActive = false

                    // Gapless: only recreate AudioTrack if sample rate changed
                    if (promotedDecoder.sampleRateHz != activeSampleRate) {
                        val updatedTrack = ensureAudioTrack(promotedDecoder.sampleRateHz)
                        updatedTrack?.play()
                    }

                    onTrackAutoAdvanced?.invoke(promotedTrack)
                    _telemetry.value = _telemetry.value.copy(
                        currentTrack = promotedTrack,
                        isPlaying = true,
                        positionMs = promotedDecoder.currentPositionMs,
                        durationMs = max(promotedTrack.durationMs, promotedDecoder.durationMs),
                        isCrossfading = false,
                        outputSampleRateHz = activeSampleRate
                    )
                } else {
                    // Fallback: check resolver synchronously if track was shorter than preload window
                    val fallbackNext = nextTrackResolver?.invoke(track)
                    if (fallbackNext != null) {
                        currentDecoder = null
                        nextDecoder = null
                        nextTrackCandidate = null
                        nextPreloadAttemptedForId = null
                        crossfadingActive = false
                        val reopened = runCatching {
                            StreamingAudioDecoder(context, Uri.parse(fallbackNext.uriString))
                        }.getOrNull()
                        if (reopened != null) {
                            currentDecoder = reopened
                            currentTrack = fallbackNext
                            if (reopened.sampleRateHz != activeSampleRate) {
                                ensureAudioTrack(reopened.sampleRateHz)?.play()
                            }
                            onTrackAutoAdvanced?.invoke(fallbackNext)
                            continue
                        }
                    }

                    // End of queue
                    currentDecoder = null
                    closeNextDecoder()
                    isPlaying = false
                    runCatching {
                        audioTrack?.pause()
                        audioTrack?.flush()
                    }
                    onPlaybackCompleted?.invoke()
                    _telemetry.value = _telemetry.value.copy(
                        isPlaying = false,
                        positionMs = totalDurationMs,
                        peakLeftDb = -60f,
                        peakRightDb = -60f,
                        limiterActive = false,
                        isCrossfading = false
                    )
                }
            }
        }

        closeAllDecoders()
        releaseAudioTrack()
    }

    private fun pullResampledStereo(
        decoder: StreamingAudioDecoder,
        targetFrames: Int,
        targetRateHz: Int
    ): FloatArray {
        val srcRate = decoder.sampleRateHz.coerceAtLeast(8000)
        if (srcRate == targetRateHz) {
            val buf = FloatArray(targetFrames * 2)
            decoder.readStereoFloatSamples(buf, buf.size)
            return buf
        }
        val srcFramesNeeded = ((targetFrames.toDouble() * srcRate) / targetRateHz).toInt().coerceAtLeast(1)
        val raw = FloatArray(srcFramesNeeded * 2)
        val readSamples = decoder.readStereoFloatSamples(raw, raw.size)
        val readFrames = readSamples / 2
        if (readFrames <= 0) return FloatArray(targetFrames * 2)
        val resampled = CrossfadeMixer.resampleStereo(raw, readFrames, srcRate, targetRateHz)
        return if (resampled.size >= targetFrames * 2) {
            resampled
        } else {
            resampled.copyOf(targetFrames * 2)
        }
    }

    private fun createAudioTrack(sampleRateHz: Int, useFloat: Boolean): AudioTrack? {
        val encoding = if (useFloat) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_STEREO,
            encoding
        )
        if (minBuf <= 0) return null

        val bytesPerFrame = if (useFloat) 8 else 4
        val bufferSize = max(minBuf * 2, CHUNK_FRAMES * bytesPerFrame * 2)

        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRateHz)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(encoding)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track
            } else {
                track.release()
                null
            }
        }.getOrNull()
    }

    companion object {
        private const val CHUNK_FRAMES = 2048
    }
}
