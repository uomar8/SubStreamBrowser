package com.substream.browser.ai

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class AiModelKind { LLM, WHISPER }

data class AiModelSpec(
    val id: String,
    val name: String,
    val kind: AiModelKind,
    val fileName: String,
    val downloadUrl: String,
    val approxSizeMb: Int,
    val description: String,
)

data class AiModelDownloadState(
    val spec: AiModelSpec,
    val isDownloaded: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val isDownloading: Boolean = false,
    val statusText: String = "",
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Manages opt-in on-device AI model downloads (LiteRT-LM LLMs + Whisper.cpp ASR models)
 * in app-private [Context.getFilesDir]/ai_models with resumable HTTP Range downloads,
 * atomic .part -> final rename, and local file import.
 */
class AiModelManager(
    context: Context,
    private val httpClient: OkHttpClient,
) {
    companion object {
        val CATALOG: List<AiModelSpec> = listOf(
            // AI-NOTE: LiteRT-LM Engine loads ONLY .litertlm files. MediaPipe .task files fail to load (ADR-008).
            AiModelSpec(
                id = "gemma4_e4b_it",
                name = "Gemma 4 E4B (Flagship AI)",
                kind = AiModelKind.LLM,
                fileName = "gemma-4-E4B-it.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
                approxSizeMb = 3600,
                description = "Google Gemma 4 E4B (Apache-2.0) — best multilingual & Arabic accuracy for 10GB+ RAM (~3.6 GB)",
            ),
            AiModelSpec(
                id = "gemma4_e2b_it",
                name = "Gemma 4 E2B (Balanced AI)",
                kind = AiModelKind.LLM,
                fileName = "gemma-4-E2B-it.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                approxSizeMb = 2600,
                description = "Google Gemma 4 E2B (Apache-2.0) — strong multilingual translation for 8GB+ RAM (~2.6 GB)",
            ),
            AiModelSpec(
                id = "qwen25_1_5b_q8",
                name = "Qwen 2.5 1.5B (Context AI)",
                kind = AiModelKind.LLM,
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                approxSizeMb = 1550,
                description = "Best context-aware idioms, tone & Arabic gender/pronoun accuracy (~1.5 GB)",
            ),
            AiModelSpec(
                id = "deepseek_r1_1_5b_q8",
                name = "DeepSeek-R1 Qwen 1.5B (Reasoning AI)",
                kind = AiModelKind.LLM,
                fileName = "DeepSeek-R1-Distill-Qwen-1.5B_multi-prefill-seq_q8_ekv4096.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/DeepSeek-R1-Distill-Qwen-1.5B/resolve/main/DeepSeek-R1-Distill-Qwen-1.5B_multi-prefill-seq_q8_ekv4096.litertlm",
                approxSizeMb = 1750,
                description = "Deep reasoning local LLM for Quality / Max Cinema translation (~1.75 GB)",
            ),
            AiModelSpec(
                id = "qwen3_0_6b",
                name = "Qwen 3 0.6B (Fast Context AI)",
                kind = AiModelKind.LLM,
                fileName = "Qwen3-0.6B.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
                approxSizeMb = 585,
                description = "Lighter & faster local LLM for 4–6 GB RAM phones (~585 MB)",
            ),
            AiModelSpec(
                id = "whisper_tiny",
                name = "Whisper Tiny (99 Languages)",
                kind = AiModelKind.WHISPER,
                fileName = "ggml-tiny.bin",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin",
                approxSizeMb = 75,
                description = "Fastest offline video-to-subtitle ASR (~75 MB)",
            ),
            AiModelSpec(
                id = "whisper_base_q5",
                name = "Whisper Base Q5 (Fast Quantized)",
                kind = AiModelKind.WHISPER,
                fileName = "ggml-base-q5_1.bin",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
                approxSizeMb = 57,
                description = "Quantized Base — faster & smaller than full Base (~57 MB)",
            ),
            AiModelSpec(
                id = "whisper_base",
                name = "Whisper Base (99 Languages)",
                kind = AiModelKind.WHISPER,
                fileName = "ggml-base.bin",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
                approxSizeMb = 142,
                description = "Full-precision Base offline ASR (~142 MB)",
            ),
            AiModelSpec(
                id = "whisper_small_q5",
                name = "Whisper Small Q5 (High Accuracy)",
                kind = AiModelKind.WHISPER,
                fileName = "ggml-small-q5_1.bin",
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
                approxSizeMb = 181,
                description = "Best accuracy for fast dialogue & Arabic/non-English (~181 MB)",
            ),
        )
    }

    private val appContext = context.applicationContext
    private val modelsDir = File(appContext.filesDir, "ai_models").apply { mkdirs() }
    private val prefs = appContext.getSharedPreferences("substream_ai_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    val deviceProfile: DeviceAiProfile = DeviceAiProfiler.inspect(appContext)
    val tuning = AiTuningPrefs(appContext, deviceProfile)

    private val _states = MutableStateFlow<List<AiModelDownloadState>>(emptyList())
    val states: StateFlow<List<AiModelDownloadState>> = _states.asStateFlow()

    private val _selectedLlmId = MutableStateFlow(prefs.getString("selected_llm_id", null))
    val selectedLlmId: StateFlow<String?> = _selectedLlmId.asStateFlow()

    private val _selectedWhisperId = MutableStateFlow(prefs.getString("selected_whisper_id", null))
    val selectedWhisperId: StateFlow<String?> = _selectedWhisperId.asStateFlow()
    @Volatile var onLlmModelDeleted: ((String) -> Unit)? = null

    init {
        refreshStates()
    }

    /** AI-NOTE: Persists user's chosen downloaded model per kind (switches autoSelectModels off). */
    fun selectModel(spec: AiModelSpec) {
        com.substream.browser.model.AiTrace.log("AI_MODEL", "select id=${spec.id} kind=${spec.kind.name}")
        tuning.update { it.copy(autoSelectModels = false) }
        when (spec.kind) {
            AiModelKind.LLM -> {
                prefs.edit().putString("selected_llm_id", spec.id).apply()
                _selectedLlmId.value = spec.id
            }
            AiModelKind.WHISPER -> {
                prefs.edit().putString("selected_whisper_id", spec.id).apply()
                _selectedWhisperId.value = spec.id
            }
        }
    }

    fun isActiveSelection(spec: AiModelSpec): Boolean {
        val activeFile = when (spec.kind) {
            AiModelKind.LLM -> getActiveLlmModelFile()
            AiModelKind.WHISPER -> getActiveWhisperModelFile()
        }
        return activeFile != null && activeFile.name == spec.fileName
    }

    fun refreshStates() {
        _states.value = CATALOG.map { spec ->
            val file = fileFor(spec)
            val part = partFileFor(spec)
            val existing = _states.value.firstOrNull { it.spec.id == spec.id }
            if (existing?.isDownloading == true) {
                existing
            } else if (file.exists() && file.length() > 10L * 1024L * 1024L) {
                val mb = file.length() / (1024.0 * 1024.0)
                AiModelDownloadState(
                    spec = spec,
                    isDownloaded = true,
                    downloadedBytes = file.length(),
                    totalBytes = file.length(),
                    isDownloading = false,
                    statusText = String.format(Locale.US, "Ready on device (%.0f MB)", mb),
                )
            } else if (part.exists() && part.length() > 0L) {
                val mb = part.length() / (1024.0 * 1024.0)
                AiModelDownloadState(
                    spec = spec,
                    isDownloaded = false,
                    downloadedBytes = part.length(),
                    totalBytes = spec.approxSizeMb * 1024L * 1024L,
                    isDownloading = false,
                    statusText = String.format(Locale.US, "Paused (%.0f MB downloaded — tap to resume)", mb),
                )
            } else {
                AiModelDownloadState(
                    spec = spec,
                    isDownloaded = false,
                    statusText = "Not downloaded (~${spec.approxSizeMb} MB)",
                )
            }
        }
    }

    fun fileFor(spec: AiModelSpec): File = File(modelsDir, spec.fileName)
    private fun partFileFor(spec: AiModelSpec): File = File(modelsDir, "${spec.fileName}.part")

    /** Returns the active downloaded LLM (Auto mode uses DeviceAiProfiler recommendation; Manual uses user pick). */
    fun getActiveLlmModelFile(): File? {
        val targetId = if (tuning.config.value.autoSelectModels) deviceProfile.recommendedLlmId else _selectedLlmId.value
        val chosen = targetId?.let { id -> CATALOG.firstOrNull { it.id == id && it.kind == AiModelKind.LLM } }
            ?.let { fileFor(it) }
        if (chosen != null && chosen.exists() && chosen.length() > 10L * 1024L * 1024L) return chosen
        CATALOG.filter { it.kind == AiModelKind.LLM }.forEach { spec ->
            val f = fileFor(spec)
            if (f.exists() && f.length() > 10L * 1024L * 1024L) return f
        }
        return modelsDir.listFiles()?.firstOrNull { f ->
            (f.name.endsWith(".litertlm", true)) && f.length() > 10L * 1024L * 1024L
        }
    }

    /** Returns any legacy MediaPipe .task files on disk (incompatible with LiteRT-LM, see ADR-008). */
    fun legacyTaskFiles(): List<File> =
        modelsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".task", ignoreCase = true) }.orEmpty()

    /** Deletes legacy .task files to reclaim storage and refreshes model states. */
    fun deleteLegacyTaskModels(): Int {
        val removed = legacyTaskFiles().count { it.delete() }
        refreshStates()
        return removed
    }

    /** Returns the active downloaded Whisper .bin (Auto mode uses DeviceAiProfiler recommendation; Manual uses user pick). */
    fun getActiveWhisperModelFile(): File? {
        val targetId = if (tuning.config.value.autoSelectModels) deviceProfile.recommendedWhisperId else _selectedWhisperId.value
        val chosen = targetId?.let { id -> CATALOG.firstOrNull { it.id == id && it.kind == AiModelKind.WHISPER } }
            ?.let { fileFor(it) }
        if (chosen != null && chosen.exists() && chosen.length() > 10L * 1024L * 1024L) return chosen
        val base = CATALOG.firstOrNull { it.id == "whisper_base" }?.let { fileFor(it) }
        if (base != null && base.exists() && base.length() > 10L * 1024L * 1024L) return base
        val tiny = CATALOG.firstOrNull { it.id == "whisper_tiny" }?.let { fileFor(it) }
        if (tiny != null && tiny.exists() && tiny.length() > 10L * 1024L * 1024L) return tiny
        return modelsDir.listFiles()?.firstOrNull { f ->
            f.name.endsWith(".bin", true) && f.length() > 10L * 1024L * 1024L
        }
    }

    fun startDownload(modelId: String) {
        val spec = CATALOG.firstOrNull { it.id == modelId } ?: return
        if (activeJobs[modelId]?.isActive == true) return

        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val dest = fileFor(spec)
            val part = partFileFor(spec)
            updateSpec(modelId) { it.copy(isDownloading = true, statusText = "Connecting to Hugging Face...") }
            runCatching {
                val existingBytes = if (part.exists()) part.length() else 0L
                val parallelOk = if (existingBytes == 0L) {
                    com.substream.browser.data.ParallelRangeDownloader.tryDownload(
                        client = httpClient,
                        url = spec.downloadUrl,
                        destPart = part,
                    ) { done, tot, mbps ->
                        val rem = (tot - done).coerceAtLeast(0L)
                        val etaSec = if (mbps > 0.05) ((rem / (1024.0 * 1024.0)) / mbps).toLong() else -1L
                        val etaTxt = when {
                            etaSec < 0L -> ""
                            etaSec >= 60L -> " · ${etaSec / 60}m${etaSec % 60}s"
                            else -> " · ${etaSec}s"
                        }
                        val status = String.format(Locale.US, "4x %.0f / %.0f MB · %.1f MB/s%s", done / 1048576.0, tot / 1048576.0, mbps, etaTxt)
                        updateSpec(modelId) { it.copy(isDownloading = true, downloadedBytes = done, totalBytes = tot, statusText = status) }
                        ModelDownloadService.startOrUpdate(appContext, "${spec.name}: $status")
                    }
                } else false

                if (parallelOk) {
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
                    val finalMb = dest.length() / (1024.0 * 1024.0)
                    updateSpec(modelId) {
                        it.copy(
                            isDownloaded = true,
                            isDownloading = false,
                            downloadedBytes = dest.length(),
                            totalBytes = dest.length(),
                            statusText = String.format(Locale.US, "Ready on device (%.0f MB)", finalMb),
                        )
                    }
                } else {
                val reqBuilder = Request.Builder()
                    .url(spec.downloadUrl)
                    .header("User-Agent", "SubStreamBrowser/1.1")
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 416 && existingBytes > 0L) {
                        runCatching { part.delete() }
                        error("Partial file out of range (cleared) — tap Download to retry")
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        error("HTTP ${resp.code}")
                    }
                    val append = (resp.code == 206 && existingBytes > 0L)
                    val body = resp.body ?: error("Empty response")
                    val remainingLen = body.contentLength()
                    val totalLen = when {
                        remainingLen > 0L && append -> existingBytes + remainingLen
                        remainingLen > 0L -> remainingLen
                        else -> spec.approxSizeMb * 1024L * 1024L
                    }
                    var written = if (append) existingBytes else 0L
                    val dlStartMs = System.currentTimeMillis()
                    var sessionWritten = 0L
                    var lastReportMs = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (isActive) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                written += read
                                sessionWritten += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 400L) {
                                    lastReportMs = now
                                    val doneMb = written / (1024.0 * 1024.0)
                                    val totMb = totalLen / (1024.0 * 1024.0)
                                    val elapsedSec = ((now - dlStartMs).coerceAtLeast(500L)) / 1000.0
                                    val mbPerSec = (sessionWritten / (1024.0 * 1024.0)) / elapsedSec
                                    val remBytes = (totalLen - written).coerceAtLeast(0L)
                                    val etaSec = if (mbPerSec > 0.05) ((remBytes / (1024.0 * 1024.0)) / mbPerSec).toLong() else -1L
                                    val etaTxt = when {
                                        etaSec < 0L -> ""
                                        etaSec >= 60L -> " · ${etaSec / 60}m${etaSec % 60}s"
                                        else -> " · ${etaSec}s"
                                    }
                                    val status = String.format(Locale.US, "%.0f / %.0f MB · %.1f MB/s%s", doneMb, totMb, mbPerSec, etaTxt)
                                    updateSpec(modelId) {
                                        it.copy(
                                            isDownloading = true,
                                            downloadedBytes = written,
                                            totalBytes = totalLen,
                                            statusText = status,
                                        )
                                    }
                                    ModelDownloadService.startOrUpdate(appContext, "${spec.name}: $status")
                                }
                            }
                        }
                    }
                    if (!isActive) return@use
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                    val finalMb = dest.length() / (1024.0 * 1024.0)
                    updateSpec(modelId) {
                        it.copy(
                            isDownloaded = true,
                            isDownloading = false,
                            downloadedBytes = dest.length(),
                            totalBytes = dest.length(),
                            statusText = String.format(Locale.US, "Ready on device (%.0f MB)", finalMb),
                        )
                    }
                }
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) {
                    refreshStates()
                } else {
                    val partBytes = if (part.exists()) part.length() else 0L
                    updateSpec(modelId) {
                        it.copy(
                            isDownloading = false,
                            downloadedBytes = partBytes,
                            statusText = "Failed: ${err.message}",
                        )
                    }
                }
            }
        }
        synchronized(activeJobs) {
            if (activeJobs[modelId]?.isActive == true) return
            activeJobs[modelId] = job
        }
        job.invokeOnCompletion {
            activeJobs.remove(modelId, job)
            if (activeJobs.isEmpty()) {
                ModelDownloadService.stop(appContext)
            }
        }
        job.start()
        ModelDownloadService.startOrUpdate(appContext, "Downloading ${spec.name}…")
    }

    fun cancelDownload(modelId: String) {
        activeJobs.remove(modelId)?.cancel()
        if (activeJobs.isEmpty()) {
            ModelDownloadService.stop(appContext)
        }
        updateSpec(modelId) { it.copy(isDownloading = false, statusText = "Cancelled") }
        refreshStates()
    }

    fun deleteModel(modelId: String) {
        activeJobs.remove(modelId)?.cancel()
        if (activeJobs.isEmpty()) {
            ModelDownloadService.stop(appContext)
        }
        val spec = CATALOG.firstOrNull { it.id == modelId } ?: return
        runCatching { fileFor(spec).delete() }
        runCatching { partFileFor(spec).delete() }
        if (spec.kind == AiModelKind.LLM) onLlmModelDeleted?.invoke(modelId)
        refreshStates()
    }

    /** Copies a user-selected .litertlm / .task / .bin model into app-private storage so native C++ can mmap it cleanly. */
    suspend fun importLocalModel(uri: Uri, displayName: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = displayName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            val dest = File(modelsDir, safeName)
            val tmp = File(modelsDir, "$safeName.part")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: error("Cannot read selected file")
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
            refreshStates()
            dest
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    private fun updateSpec(modelId: String, transform: (AiModelDownloadState) -> AiModelDownloadState) {
        _states.update { list ->
            list.map { if (it.spec.id == modelId) transform(it) else it }
        }
    }
}
