package com.substream.browser.subtitle

import android.content.Context
import com.substream.browser.ai.AiModelManager
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import dev.ffmpegkit.whisper.WhisperModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

private data class WhisperAudioChunk(
    val pcm: ShortArray,
    val startMs: Long,
    val durationMs: Long,
    val gen: Long,
)

/**
 * On-Device Offline Voice-to-Subtitle engine powered by whisper.cpp (`dev.ffmpegkit.whisper`).
 *
 * Receives 10-second 16 kHz mono PCM windows pre-fetched AHEAD of playback (with exact
 * `presentationTimeUs` timestamps and backpressure via [pendingCount]), runs
 * `Whisper.transcribe(...)` on a single background worker, and emits timestamped [SubtitleCue]s.
 */
class WhisperSubtitleEngine(
    context: Context,
    private val modelManager: AiModelManager,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val chunkQueue = Channel<WhisperAudioChunk>(capacity = 8)
    private val modelMutex = kotlinx.coroutines.sync.Mutex()
    private val sessionGen = java.util.concurrent.atomic.AtomicLong(0)
    val pendingCount = AtomicInteger(0)

    @Volatile private var model: WhisperModel? = null
    @Volatile private var loadedPath: String? = null
    @Volatile private var isRunning = false
    @Volatile private var onCuesProduced: ((List<SubtitleCue>) -> Unit)? = null
    @Volatile private var onStatusChanged: ((String) -> Unit)? = null
    @Volatile private var onWindowCompleted: ((windowEndMs: Long, processingMs: Long, durationMs: Long) -> Unit)? = null

    private val consumerStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun ensureConsumerStarted() {
        if (!consumerStarted.compareAndSet(false, true)) return
        scope.launch {
            for (chunk in chunkQueue) {
                try {
                    if (!isRunning || chunk.gen != sessionGen.get()) continue
                    val windowStartMs = chunk.startMs
                    val windowEndMs = windowStartMs + chunk.durationMs
                    val tuningCfg = modelManager.tuning.config.value
                    val rms = computeRms(chunk.pcm)
                    val vad = SpeechVadDetector.assessWindow(chunk.pcm, tuningCfg.whisperSilenceRms.toDouble())
                    if (rms < tuningCfg.whisperSilenceRms.toDouble() || !vad.hasSpeech) {
                        AiTrace.log("WHISPER_VAD", "skip @${windowStartMs}ms rms=${rms.toInt()} speech=${(vad.speechRatio * 100).toInt()}%")
                        if (chunk.gen == sessionGen.get()) onWindowCompleted?.invoke(windowEndMs, 0L, chunk.durationMs)
                        continue
                    }
                    runCatching {
                        val wavFile = File(appContext.cacheDir, "whisper_live_chunk.wav")
                        writeWav16kMono(wavFile, chunk.pcm)
                        val maxCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
                        val threadsUsed = tuningCfg.whisperThreads.coerceIn(2, maxCores)
                        val result = modelMutex.withLock {
                            if (chunk.gen != sessionGen.get()) return@runCatching
                            val activeModel = model ?: return@runCatching
                            AiTrace.setWhisperState(com.substream.browser.model.AiRunState.ACTIVE, threadsUsed)
                            Whisper.transcribe(
                                model = activeModel,
                                audioPath = wavFile.absolutePath,
                                config = WhisperConfig(
                                    language = "auto",
                                    translate = false,
                                    threads = threadsUsed,
                                    maxSegmentLength = 84,
                                    printTimestamps = true,
                                ),
                            )
                        }
                        if (chunk.gen != sessionGen.get()) return@runCatching
                        AiTrace.log(
                            "WHISPER_WINDOW",
                            "@${windowStartMs}ms dur=${chunk.durationMs}ms ms=${result.processingTimeMs} segs=${result.segments.size} textLen=${result.text.length}",
                        )
                        AiTrace.recordWhisperWindow(result.processingTimeMs, chunk.durationMs)
                        var cueIdx = 0
                        val cues = result.segments.flatMap { seg ->
                            val cleaned = cleanWhisperText(seg.text)
                            if (cleaned.isEmpty()) emptyList()
                            else {
                                val segStart = windowStartMs + seg.startMs.coerceAtLeast(0L)
                                val segEnd = windowStartMs + seg.endMs.coerceAtLeast(seg.startMs + 1200L)
                                com.substream.browser.subtitle.WhisperCueDeduplicator
                                    .splitLongSegment(segStart, segEnd, cleaned, maxDurationMs = 6_500L, maxChars = 84)
                                    .map { s -> SubtitleCue(index = cueIdx++, startMs = s.startMs, endMs = s.endMs, text = s.text) }
                            }
                        }.ifEmpty {
                            val fallbackText = cleanWhisperText(result.text)
                            if (fallbackText.isNotEmpty()) {
                                com.substream.browser.subtitle.WhisperCueDeduplicator
                                    .splitLongSegment(windowStartMs, windowEndMs, fallbackText, maxDurationMs = 6_500L, maxChars = 84)
                                    .mapIndexed { i, s -> SubtitleCue(i, s.startMs, s.endMs, s.text) }
                            } else emptyList()
                        }
                        if (chunk.gen != sessionGen.get()) return@runCatching
                        if (cues.isNotEmpty()) {
                            cues.forEach { c -> AiTrace.recordAiSubtitleQa(c.startMs, c.endMs, c.text, c.translatedText.orEmpty()) }
                            AiTrace.log("WHISPER_CUES", "emitted=${cues.size} @${windowStartMs}ms")
                            onCuesProduced?.invoke(cues)
                        }
                        if (chunk.gen == sessionGen.get()) {
                            onWindowCompleted?.invoke(windowEndMs, result.processingTimeMs, chunk.durationMs)
                        }
                    }.onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        if (chunk.gen == sessionGen.get()) {
                            AiTrace.log("WHISPER_ERR", "chunk ${err.javaClass.simpleName}: ${err.message?.take(160)}")
                            onStatusChanged?.invoke("Whisper chunk error: ${err.message}")
                            onWindowCompleted?.invoke(windowEndMs, 0L, chunk.durationMs)
                        }
                    }
                } finally {
                    pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
                }
            }
        }
    }

    fun isModelAvailable(): Boolean = modelManager.states.value.any {
        it.spec.kind == com.substream.browser.ai.AiModelKind.WHISPER && it.isDownloaded
    }
    fun isModelLoaded(): Boolean = model != null && model?.isValid == true
    fun tuningConfig(): com.substream.browser.ai.AiTuningConfig = modelManager.tuning.config.value

    fun start(
        onCues: (List<SubtitleCue>) -> Unit,
        onStatus: (String) -> Unit,
        onWindowDone: (windowEndMs: Long, processingMs: Long, durationMs: Long) -> Unit = { _, _, _ -> },
    ) {
        idleReleaseJob?.cancel()
        idleReleaseJob = null
        ensureConsumerStarted()
        clearPending()
        val myGen = sessionGen.get()
        onCuesProduced = onCues
        onStatusChanged = onStatus
        onWindowCompleted = onWindowDone
        isRunning = true
        val threads = modelManager.tuning.config.value.whisperThreads
        AiTrace.setWhisperState(com.substream.browser.model.AiRunState.LOADING, threads)
        AiTrace.log("WHISPER_LOAD", "start requested")
        scope.launch {
            val file = modelManager.getActiveWhisperModelFile()
            if (myGen != sessionGen.get()) return@launch
            if (file == null) {
                isRunning = false
                AiTrace.setWhisperState(com.substream.browser.model.AiRunState.IDLE)
                AiTrace.log("WHISPER_LOAD", "no .bin model found")
                onStatus("No Whisper model downloaded. Open Settings → On-Device AI Models to download Whisper Tiny (~75 MB).")
                return@launch
            }
            modelMutex.withLock {
                if (myGen != sessionGen.get()) return@withLock
                if (model == null || loadedPath != file.absolutePath || model?.isValid != true) {
                    onStatus("Loading ${file.name} on-device...")
                    runCatching {
                        val old = model
                        model = null
                        loadedPath = null
                        old?.let { runCatching { Whisper.releaseModel(it) } }
                        val loaded = Whisper.loadModel(appContext, file.absolutePath)
                        if (myGen != sessionGen.get()) {
                            runCatching { Whisper.releaseModel(loaded) }
                            return@withLock
                        }
                        model = loaded
                        loadedPath = file.absolutePath
                        AiTrace.whisperModelLoaded = true
                        AiTrace.log("WHISPER_LOAD", "ok ${file.name} size=${file.length() / 1048576}MB")
                        AiTrace.recordWhisperModel(file.name, threads)
                        onStatus("Buffering Whisper subtitles (${file.name})...")
                    }.onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        AiTrace.log("WHISPER_ERR", "load FAILED ${err.javaClass.simpleName}: ${err.message?.take(160)}")
                        if (myGen == sessionGen.get()) {
                            isRunning = false
                            onStatus("Whisper load failed: ${err.message}")
                        }
                    }
                } else {
                    AiTrace.log("WHISPER_LOAD", "reusing ${file.name}")
                    AiTrace.recordWhisperModel(file.name, threads)
                    onStatus("Buffering Whisper subtitles (${file.name})...")
                }
            }
        }
    }

    fun enqueueAudioWindow(pcm16kMono: ShortArray, windowStartMs: Long, windowDurationMs: Long = 3000L) {
        if (!isRunning || model == null) return
        ensureConsumerStarted()
        val gen = sessionGen.get()
        pendingCount.incrementAndGet()
        if (!chunkQueue.trySend(WhisperAudioChunk(pcm16kMono, windowStartMs, windowDurationMs, gen)).isSuccess) {
            pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            AiTrace.log("WHISPER_WINDOW", "queue full, dropped @${windowStartMs}ms")
        }
    }

    fun clearPending() {
        sessionGen.incrementAndGet()
        while (chunkQueue.tryReceive().isSuccess) {
            pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    private var idleReleaseJob: kotlinx.coroutines.Job? = null

    fun stop() {
        isRunning = false
        clearPending()
        onCuesProduced = null
        onStatusChanged = null
        onWindowCompleted = null
        AiTrace.setWhisperState(com.substream.browser.model.AiRunState.IDLE)
        idleReleaseJob?.cancel()
        idleReleaseJob = scope.launch {
            val (availMb, lowMem) = com.substream.browser.ai.DeviceAiProfiler.readMemoryInfo(appContext)
            val delayMs = com.substream.browser.player.AdaptiveBudgets.idleEvictTimeoutMs(60_000L, availMb, lowMem)
            kotlinx.coroutines.delay(delayMs)
            if (!isRunning) release()
        }
    }

    fun release() {
        stop()
        val releaseGen = sessionGen.get()
        scope.launch {
            modelMutex.withLock {
                if (sessionGen.get() != releaseGen) return@withLock
                val m = model
                model = null
                loadedPath = null
                AiTrace.whisperModelLoaded = false
                if (m != null) {
                    runCatching { Whisper.releaseModel(m) }
                }
            }
        }
    }

    data class WhisperTestResult(
        val sourceLabel: String,
        val modelName: String,
        val paramsSummary: String,
        val sampleCount: Int,
        val durationMs: Long,
        val measuredRms: Double,
        val silenceThreshold: Int,
        val processingMs: Long,
        val rawText: String,
        val rawSegments: List<String>,
        val cleanedCues: List<String>,
        val error: String? = null,
        val expectedTranscript: String = "",
    )

    /** Reads a bundled 16kHz mono 16-bit PCM WAV from assets into a ShortArray. */
    fun loadAssetWav16kMono(assetName: String): ShortArray {
        val bytes = appContext.assets.open(assetName).use { it.readBytes() }
        if (bytes.size <= 44) return ShortArray(0)
        // Find "data" chunk cleanly in case WAV has extra metadata chunks
        var dataOffset = 44
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                dataOffset = pos + 8
                break
            }
            pos += 8 + size.coerceAtLeast(0)
        }
        val pcmLen = ((bytes.size - dataOffset) / 2).coerceAtLeast(0)
        val bb = ByteBuffer.wrap(bytes, dataOffset, pcmLen * 2).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(pcmLen) { bb.short }
    }

    /** Runs a full end-to-end Whisper.cpp diagnostic test on 16kHz mono PCM, returning input stats, params, raw & cleaned outputs. */
    suspend fun runDiagnosticAudioTest(
        pcm16kMono: ShortArray,
        sourceLabel: String,
        expectedTranscript: String = "",
    ): WhisperTestResult = withContext(Dispatchers.IO) {
        val tuning = modelManager.tuning.config.value
        val file = modelManager.getActiveWhisperModelFile()
        val rms = computeRms(pcm16kMono)
        val durMs = (pcm16kMono.size.toLong() * 1000L) / 16_000L
        val maxCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val threads = tuning.whisperThreads.coerceIn(2, maxCores)
        val paramsStr = "model=${file?.name ?: "None"} | threads=$threads | lang=auto | translate=false | " +
            "maxSegLen=84 | printTs=true | silenceRms=${tuning.whisperSilenceRms} | win=${tuning.whisperWindowSec}s"

        if (file == null) {
            return@withContext WhisperTestResult(
                sourceLabel, "None", paramsStr, pcm16kMono.size, durMs, rms, tuning.whisperSilenceRms,
                0L, "", emptyList(), emptyList(), "No Whisper .bin model downloaded.", expectedTranscript,
            )
        }
        runCatching {
            val result = modelMutex.withLock {
                val cached = model
                val activeModel = if (cached != null && loadedPath == file.absolutePath && cached.isValid) {
                    cached
                } else {
                    AiTrace.setWhisperState(com.substream.browser.model.AiRunState.LOADING, threads)
                    val old = model; model = null; loadedPath = null
                    old?.let { runCatching { Whisper.releaseModel(it) } }
                    Whisper.loadModel(appContext, file.absolutePath).also {
                        model = it; loadedPath = file.absolutePath
                        AiTrace.recordWhisperModel(file.name, threads)
                    }
                }
                val wavFile = File(appContext.cacheDir, "whisper_diag_test.wav")
                writeWav16kMono(wavFile, pcm16kMono)
                AiTrace.setWhisperState(com.substream.browser.model.AiRunState.ACTIVE, threads)
                Whisper.transcribe(
                    model = activeModel,
                    audioPath = wavFile.absolutePath,
                    config = WhisperConfig(
                        language = "auto",
                        translate = false,
                        threads = threads,
                        maxSegmentLength = 84,
                        printTimestamps = true,
                    ),
                )
            }
            AiTrace.recordWhisperWindow(result.processingTimeMs, durMs)
            val rawSegs = result.segments.map { s -> "[${s.startMs}..${s.endMs}ms] ${s.text.trim()}" }
            val cleaned = result.segments.flatMap { s ->
                val c = cleanWhisperText(s.text)
                if (c.isEmpty()) emptyList()
                else com.substream.browser.subtitle.WhisperCueDeduplicator
                    .splitLongSegment(s.startMs, s.endMs, c, maxDurationMs = 6_500L, maxChars = 84)
                    .map { part -> "[${part.startMs}..${part.endMs}ms] ${part.text}" }
            }
            WhisperTestResult(
                sourceLabel = sourceLabel,
                modelName = file.name,
                paramsSummary = paramsStr,
                sampleCount = pcm16kMono.size,
                durationMs = durMs,
                measuredRms = rms,
                silenceThreshold = tuning.whisperSilenceRms,
                processingMs = result.processingTimeMs,
                rawText = result.text,
                rawSegments = rawSegs,
                cleanedCues = cleaned,
                expectedTranscript = expectedTranscript,
            )
        }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            WhisperTestResult(
                sourceLabel, file.name, paramsStr, pcm16kMono.size, durMs, rms, tuning.whisperSilenceRms,
                0L, "", emptyList(), emptyList(), "${e.javaClass.simpleName}: ${e.message?.take(140)}", expectedTranscript,
            )
        }
    }

    internal companion object {
        private val NOISE_TAG_RE = Regex("""\[(?:BLANK_AUDIO|MUSIC|APPLAUSE|SILENCE|LAUGHTER)\]""", RegexOption.IGNORE_CASE)
        private val HALLUCINATION_PHRASES = listOf(
            "thank you for watching",
            "thanks for watching",
            "please subscribe",
            "subtitles by",
            "amara.org",
            "captioning by",
            "transcribed by",
            "translated by",
        )

        /** Generates a challenging 5s 16kHz PCM stress signal (silence + speech-band tones + burst + silence). */
        fun generateDifficultStressPcm(seconds: Int = 5): ShortArray {
            val sr = 16_000
            val total = sr * seconds.coerceIn(2, 10)
            return ShortArray(total) { i ->
                val t = i.toDouble() / sr
                when {
                    t < 0.8 || t > seconds - 0.8 -> 12 // Quiet silence segments
                    t in 2.2..2.7 -> ((kotlin.math.sin(2.0 * Math.PI * 190.0 * t) + 0.5 * kotlin.math.sin(2.0 * Math.PI * 620.0 * t)) * 5000.0).toInt().toShort()
                    else -> (kotlin.math.sin(2.0 * Math.PI * 340.0 * t) * 2800.0).toInt().toShort()
                }
            }
        }

        fun isHallucination(text: String): Boolean {
            val lower = text.lowercase()
            if (HALLUCINATION_PHRASES.any { lower.contains(it) }) return true
            val words = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size >= 4) {
                var run = 1
                for (i in 1 until words.size) {
                    if (words[i] == words[i - 1]) {
                        run++
                        if (run >= 4) return true
                    } else {
                        run = 1
                    }
                }
            }
            return false
        }

        fun cleanWhisperText(raw: String): String {
            val cleaned = raw.trim().replace(NOISE_TAG_RE, "").trim()
            return if (cleaned.isEmpty() || isHallucination(cleaned)) "" else cleaned
        }

        fun computeRms(pcm: ShortArray): Double {
            if (pcm.isEmpty()) return 0.0
            var sumSq = 0.0
            var count = 0
            for (i in pcm.indices step 4) {
                val v = pcm[i].toDouble()
                sumSq += v * v
                count++
            }
            return kotlin.math.sqrt(sumSq / count.coerceAtLeast(1))
        }
    }

    private fun writeWav16kMono(file: File, pcm: ShortArray) {
        val dataBytes = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(16_000) // Sample rate
            putInt(16_000 * 2) // Byte rate
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()

        val pcmBytes = ByteArray(dataBytes)
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) bb.putShort(s)

        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmBytes)
        }
    }
}
