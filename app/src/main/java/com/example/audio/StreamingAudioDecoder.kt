package com.example.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Memory-efficient streaming audio decoder backed by Android's MediaExtractor + MediaCodec.
 * Decodes large high-resolution files (FLAC, WAV, ALAC, MP3, AAC/M4A, OGG, Opus) iteratively
 * in small chunks into normalized interleaved stereo Float PCM (-1f..1f) without ever loading
 * the entire file into RAM.
 */
class StreamingAudioDecoder(
    context: Context,
    uri: Uri
) {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()

    var sampleRateHz: Int = 44100
        private set
    var channelCount: Int = 2
        private set
    var pcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
        private set
    var durationMs: Long = 0L
        private set
    var currentPositionMs: Long = 0L
        private set
    var isInputEos: Boolean = false
        private set
    var isOutputEos: Boolean = false
        private set

    // Leftover decoded stereo float samples when caller requests fewer samples than a codec frame
    private var residualBuffer = FloatArray(0)
    private var residualOffset = 0

    init {
        extractor.setDataSource(context, uri, null)
        var audioTrackIndex = -1
        var trackFormat: MediaFormat? = null

        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                trackFormat = fmt
                break
            }
        }

        require(audioTrackIndex >= 0 && trackFormat != null) {
            "No audio stream found in selected file"
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
        sampleRateHz = trackFormat.getIntegerSafe(MediaFormat.KEY_SAMPLE_RATE, 44100)
        channelCount = trackFormat.getIntegerSafe(MediaFormat.KEY_CHANNEL_COUNT, 2)
        durationMs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
            trackFormat.getLong(MediaFormat.KEY_DURATION) / 1000L
        } else 0L

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
        ) {
            pcmEncoding = trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
        }

        val mediaCodec = MediaCodec.createDecoderByType(mime)
        mediaCodec.configure(trackFormat, null, null, 0)
        mediaCodec.start()
        codec = mediaCodec
    }

    /**
     * Seeks cleanly to [positionMs] and flushes decoder buffers.
     */
    fun seekTo(positionMs: Long) {
        val activeCodec = codec ?: return
        val targetUs = (positionMs.coerceAtLeast(0L)) * 1000L
        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        activeCodec.flush()
        isInputEos = false
        isOutputEos = false
        residualBuffer = FloatArray(0)
        residualOffset = 0
        currentPositionMs = extractor.sampleTime.takeIf { it >= 0 }?.div(1000L) ?: positionMs
    }

    /**
     * Reads up to [targetStereoSamples] (must be even) into [outBuffer].
     * Returns actual number of stereo float samples written (always even), or 0 when EOS reached.
     */
    fun readStereoFloatSamples(outBuffer: FloatArray, targetStereoSamples: Int): Int {
        val activeCodec = codec ?: return 0
        var written = 0

        // 1. Drain residual samples from previous codec output buffer
        if (residualOffset < residualBuffer.size) {
            val available = residualBuffer.size - residualOffset
            val toCopy = min(available, targetStereoSamples - written)
            System.arraycopy(residualBuffer, residualOffset, outBuffer, written, toCopy)
            written += toCopy
            residualOffset += toCopy
            if (residualOffset >= residualBuffer.size) {
                residualBuffer = FloatArray(0)
                residualOffset = 0
            }
        }

        // 2. Decode iteratively until buffer filled or output EOS reached
        while (written < targetStereoSamples && !isOutputEos) {
            if (!isInputEos) {
                val inputIdx = activeCodec.dequeueInputBuffer(TIMEOUT_US)
                if (inputIdx >= 0) {
                    val inputBuf = activeCodec.getInputBuffer(inputIdx)
                    if (inputBuf != null) {
                        val sampleSize = extractor.readSampleData(inputBuf, 0)
                        if (sampleSize < 0) {
                            activeCodec.queueInputBuffer(
                                inputIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            isInputEos = true
                        } else {
                            val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                            activeCodec.queueInputBuffer(inputIdx, 0, sampleSize, ptsUs, 0)
                            extractor.advance()
                        }
                    }
                }
            }

            val outputIdx = activeCodec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
            when {
                outputIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val newFormat = activeCodec.outputFormat
                    sampleRateHz = newFormat.getIntegerSafe(MediaFormat.KEY_SAMPLE_RATE, sampleRateHz)
                    channelCount = newFormat.getIntegerSafe(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        newFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ) {
                        pcmEncoding = newFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                }

                outputIdx >= 0 -> {
                    val outByteBuf = activeCodec.getOutputBuffer(outputIdx)
                    if (bufferInfo.size > 0 && outByteBuf != null) {
                        outByteBuf.position(bufferInfo.offset)
                        outByteBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val decodedStereo = decodePcmToStereoFloat(
                            outByteBuf,
                            bufferInfo.size,
                            channelCount,
                            pcmEncoding
                        )
                        currentPositionMs = bufferInfo.presentationTimeUs / 1000L

                        val needed = targetStereoSamples - written
                        if (decodedStereo.size <= needed) {
                            System.arraycopy(decodedStereo, 0, outBuffer, written, decodedStereo.size)
                            written += decodedStereo.size
                        } else {
                            System.arraycopy(decodedStereo, 0, outBuffer, written, needed)
                            written += needed
                            residualBuffer = decodedStereo
                            residualOffset = needed
                        }
                    }
                    activeCodec.releaseOutputBuffer(outputIdx, false)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isOutputEos = true
                    }
                }
            }
        }

        // Ensure even stereo count
        return written - (written % 2)
    }

    fun close() {
        runCatching {
            codec?.stop()
            codec?.release()
        }
        codec = null
        runCatching { extractor.release() }
    }

    private fun MediaFormat.getIntegerSafe(key: String, fallback: Int): Int {
        return if (containsKey(key)) getInteger(key) else fallback
    }

    companion object {
        private const val TIMEOUT_US = 5_000L
        private const val ENCODING_PCM_24BIT_PACKED = 21
        private const val ENCODING_PCM_32BIT = 22

        fun decodePcmToStereoFloat(
            byteBuffer: ByteBuffer,
            byteCount: Int,
            channels: Int,
            pcmEncoding: Int
        ): FloatArray {
            val safeChannels = channels.coerceAtLeast(1)
            val ordered = byteBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)

            val monoOrMulti: FloatArray = when (pcmEncoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val count = byteCount / 4
                    FloatArray(count) { ordered.getFloat() }
                }

                ENCODING_PCM_24BIT_PACKED -> {
                    val count = byteCount / 3
                    FloatArray(count) {
                        val b0 = ordered.get().toInt() and 0xFF
                        val b1 = ordered.get().toInt() and 0xFF
                        val b2 = ordered.get().toInt() // signed high byte
                        val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                        sample24 / 8_388_608f
                    }
                }

                ENCODING_PCM_32BIT -> {
                    val count = byteCount / 4
                    FloatArray(count) { ordered.getInt() / 2_147_483_648f }
                }

                else -> { // ENCODING_PCM_16BIT default
                    val count = byteCount / 2
                    FloatArray(count) { ordered.getShort() / 32_768f }
                }
            }

            return when (safeChannels) {
                1 -> {
                    val stereo = FloatArray(monoOrMulti.size * 2)
                    for (i in monoOrMulti.indices) {
                        val s = monoOrMulti[i]
                        stereo[i * 2] = s
                        stereo[i * 2 + 1] = s
                    }
                    stereo
                }

                2 -> monoOrMulti
                else -> {
                    // Downmix multi-channel (e.g., 5.1 surround FLAC/WAV) cleanly to stereo
                    val frames = monoOrMulti.size / safeChannels
                    val stereo = FloatArray(frames * 2)
                    for (f in 0 until frames) {
                        val base = f * safeChannels
                        stereo[f * 2] = monoOrMulti[base]
                        stereo[f * 2 + 1] = monoOrMulti[base + 1]
                    }
                    stereo
                }
            }
        }
    }
}
