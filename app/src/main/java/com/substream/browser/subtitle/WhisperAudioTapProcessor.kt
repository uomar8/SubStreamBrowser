package com.substream.browser.subtitle

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.substream.browser.model.AiTrace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-overhead Media3 [BaseAudioProcessor] that silently taps ExoPlayer's decoded PCM audio
 * when Whisper ASR is enabled — works on YouTube, HLS, DASH, MP4, MKV, and Bluetooth
 * headphones with ZERO microphone permission and ZERO background room noise.
 *
 * AI-NOTE: Extends BaseAudioProcessor (reuses output DirectByteBuffer, implements Media3's
 * non-deprecated flush contract) and supports BOTH PCM_16BIT and PCM_FLOAT decoders so FFmpeg /
 * hardware float audio tracks don't silently disable Whisper.
 */
@OptIn(UnstableApi::class)
class WhisperAudioTapProcessor(
    private val getCurrentPositionMs: () -> Long,
    private val onPcmWindowReady: (pcm16kMono: ShortArray, windowStartMs: Long) -> Unit,
) : BaseAudioProcessor() {

    companion object {
        private const val TARGET_SAMPLE_RATE = 16_000
        private const val DEFAULT_WINDOW_SECONDS = 3
    }

    val enabled = AtomicBoolean(false)
    @Volatile var lastKnownPositionMs: Long = 0L

    private val bufferLock = Any()
    private var loggedFirstWindow = false
    private var windowSamples = TARGET_SAMPLE_RATE * DEFAULT_WINDOW_SECONDS
    private var ringBuffer = ShortArray(windowSamples)
    private var ringPos = 0
    private var windowStartMs = -1L
    private var resamplePhase = 0.0

    fun setWindowSeconds(sec: Int) {
        val nextSamples = TARGET_SAMPLE_RATE * sec.coerceIn(3, 25)
        synchronized(bufferLock) {
            if (nextSamples != windowSamples) {
                windowSamples = nextSamples
                ringBuffer = ShortArray(nextSamples)
                ringPos = 0
                windowStartMs = -1L
                resamplePhase = 0.0
            }
        }
    }

    fun resetBuffer() {
        synchronized(bufferLock) {
            ringPos = 0
            windowStartMs = -1L
            resamplePhase = 0.0
            loggedFirstWindow = false
        }
    }

    override fun isActive(): Boolean = super.isActive() && enabled.get()

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supported) {
            if (enabled.get()) AiTrace.log("WHISPER_TAP", "inactive: unsupported encoding=${inputAudioFormat.encoding}")
            return AudioFormat.NOT_SET
        }
        if (enabled.get()) {
            AiTrace.log(
                "WHISPER_TAP",
                "configured ${inputAudioFormat.sampleRate}Hz ch=${inputAudioFormat.channelCount} enc=${inputAudioFormat.encoding} enabled=true",
            )
        }
        resetBuffer()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val startPos = inputBuffer.position()
        if (enabled.get() && inputAudioFormat.sampleRate > 0 && inputAudioFormat.channelCount > 0) {
            tapAndDownsample(inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN))
        }
        inputBuffer.position(startPos)
        replaceOutputBuffer(remaining).put(inputBuffer).flip()
    }

    private fun tapAndDownsample(buf: ByteBuffer) {
        val channels = inputAudioFormat.channelCount
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val frameBytes = channels * bytesPerSample
        val totalFrames = buf.remaining() / frameBytes
        if (totalFrames <= 0) return

        val srcRate = inputAudioFormat.sampleRate.toDouble()
        val step = srcRate / TARGET_SAMPLE_RATE.toDouble()
        val emitted = mutableListOf<Pair<ShortArray, Long>>()

        synchronized(bufferLock) {
            if (windowStartMs < 0L) {
                val bufferedMs = (ringPos.toLong() * 1000L) / TARGET_SAMPLE_RATE
                windowStartMs = (lastKnownPositionMs - bufferedMs).coerceAtLeast(0L)
            }
            val basePos = buf.position()
            var frameIdx = resamplePhase
            while (frameIdx < totalFrames) {
                val f = frameIdx.toInt()
                val offset = basePos + f * frameBytes
                val monoSample = if (isFloat) {
                    var sum = 0f
                    for (ch in 0 until channels) sum += buf.getFloat(offset + ch * 4)
                    ((sum / channels).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                } else {
                    var sum = 0
                    for (ch in 0 until channels) sum += buf.getShort(offset + ch * 2).toInt()
                    (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                ringBuffer[ringPos++] = monoSample
                if (ringPos >= windowSamples) {
                    val copy = ringBuffer.copyOf()
                    val startMs = windowStartMs
                    ringPos = 0
                    val windowDurationMs = (windowSamples.toLong() * 1000L) / TARGET_SAMPLE_RATE
                    val nextMs = startMs + windowDurationMs
                    val pos = lastKnownPositionMs.coerceAtLeast(0L)
                    windowStartMs = if (pos > nextMs + 1500L) pos else nextMs
                    if (!loggedFirstWindow) {
                        loggedFirstWindow = true
                        AiTrace.log("WHISPER_TAP", "first window emitted @${startMs}ms")
                    }
                    emitted += copy to startMs
                }
                frameIdx += step
            }
            resamplePhase = frameIdx - totalFrames
        }
        emitted.forEach { (copy, startMs) -> onPcmWindowReady(copy, startMs) }
    }

    override fun onFlush(streamMetadata: StreamMetadata) {
        resetBuffer()
    }

    override fun onReset() {
        resetBuffer()
    }
}
