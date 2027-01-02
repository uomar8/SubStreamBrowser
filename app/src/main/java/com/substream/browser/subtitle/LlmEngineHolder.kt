package com.substream.browser.subtitle

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

data class LlmEngineKey(
    val modelPath: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val useGpu: Boolean,
    val enableAudioCpu: Boolean,
    val maxNumTokens: Int,
) {
    companion object {
        fun forModel(
            modelFile: File,
            useGpu: Boolean,
            maxNumTokens: Int,
            enableAudioCpu: Boolean = true,
        ): LlmEngineKey = LlmEngineKey(
            modelPath = modelFile.absolutePath,
            fileSizeBytes = modelFile.length(),
            lastModifiedMs = modelFile.lastModified(),
            useGpu = useGpu,
            enableAudioCpu = enableAudioCpu,
            maxNumTokens = maxNumTokens,
        )
    }
}

/**
 * Shared single-Engine holder for LiteRT-LM 0.21.0:
 * - The ONLY owner of native `Engine` / `EngineConfig` in the entire app.
 * - Shares ONE loaded GPU OpenCL engine across text translation, Direct Audio Pro, and benchmarks
 *   (`audioBackend = Backend.CPU()` adds zero OpenCL DMA-BUFs and is bypassed on text-only turns).
 * - Uses streaming `sendMessageStream()` + `cancelProcess()` for immediate cancellation.
 * - Never calls `close()` on an Engine whose `initialize()` threw.
 */
@OptIn(ExperimentalApi::class)
class LlmEngineHolder(
    private val cacheDir: File,
    private val onMilestone: (String) -> Unit = {},
    private val gpuHealth: com.substream.browser.ai.LocalBackendHealth? = null,
    private val idleTimeoutScaler: (Long) -> Long = { it },
) {
    private val engineDispatcher = Executors
        .newSingleThreadExecutor { r -> Thread(r, "litertlm-engine").apply { isDaemon = true } }
        .asCoroutineDispatcher()

    private val leaseMutex = Mutex()
    private val activeJob = AtomicReference<Job?>(null)
    private val activeConversation = AtomicReference<Conversation?>(null)
    private val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile var activeBackendLabel: String = "Idle"
        private set
    private var currentKey: LlmEngineKey? = null
    private var engine: Engine? = null
    private var idleEvictJob: Job? = null

    /** Non-blocking eviction trigger safe to call from Main Thread (e.g., onTrimMemory). */
    fun requestEvictAsync(reason: String) {
        activeConversation.get()?.let { runCatching { it.cancelProcess() } }
        holderScope.launch { evictNow(reason) }
    }

    suspend fun <T> withLease(
        owner: String,
        key: LlmEngineKey,
        idleTimeoutMs: Long = 45_000L,
        block: suspend (LlmLease) -> T,
    ): T {
        // Preempt active consumer outside leaseMutex (deadlock-free)
        activeConversation.get()?.let { runCatching { it.cancelProcess() } }
        activeJob.getAndSet(currentCoroutineContext()[Job])?.cancelAndJoin()

        return leaseMutex.withLock {
            idleEvictJob?.cancel()
            val myJob = currentCoroutineContext()[Job]
            activeJob.set(myJob)
            try {
                val readyEngine = ensureEngineLocked(key)
                block(LlmLease(owner, readyEngine))
            } finally {
                activeConversation.getAndSet(null)?.let { conv ->
                    withContext(NonCancellable + engineDispatcher) {
                        runCatching { conv.close() }
                    }
                }
                activeJob.compareAndSet(myJob, null)
                scheduleIdleEviction(idleTimeoutScaler(idleTimeoutMs))
            }
        }
    }

    suspend fun evictNow(reason: String) {
        activeConversation.get()?.let { runCatching { it.cancelProcess() } }
        activeJob.get()?.cancelAndJoin()
        leaseMutex.withLock {
            idleEvictJob?.cancel()
            closeEngineLocked(reason)
        }
    }

    private suspend fun ensureEngineLocked(key: LlmEngineKey): Engine {
        val existing = engine
        if (existing != null && existing.isInitialized() && currentKey == key) {
            com.substream.browser.model.AiTrace.holderReuses.incrementAndGet()
            return existing
        }
        if (existing != null) {
            com.substream.browser.model.AiTrace.holderKeyMismatches.incrementAndGet()
            com.substream.browser.model.AiTrace.log("KEY_MISMATCH", "reloading engine (old=$currentKey new=$key)")
            closeEngineLocked("key_changed")
        }

        return withContext(engineDispatcher) {
            cacheDir.mkdirs()
            val initStartNs = System.nanoTime()
            val audioSuffix = if (key.enableAudioCpu) " + CPU audio" else ""
            val quarantined = key.useGpu && gpuHealth?.shouldForceCpu(key.modelPath) == true
            if (quarantined) {
                com.substream.browser.model.AiTrace.recordEvent("LM", "GPU_GUARD", kv = "bypassed=quarantined")
            }
            val tryGpu = key.useGpu && !quarantined
            val (created, label) = if (tryGpu) {
                val guardPersisted = gpuHealth?.markGpuInitStarted(key.modelPath) ?: true
                if (!guardPersisted) {
                    com.substream.browser.model.AiTrace.recordEvent("LM", "GPU_GUARD", kv = "bypassed=persist_fail")
                    onMilestone("before_llm_init_CPU")
                    val cpuCfg = EngineConfig(
                        modelPath = key.modelPath,
                        backend = Backend.CPU(),
                        audioBackend = if (key.enableAudioCpu) Backend.CPU() else null,
                        maxNumTokens = key.maxNumTokens,
                        cacheDir = cacheDir.absolutePath,
                    )
                    Engine(cpuCfg).also { it.initialize() } to "CPU (XNNPACK)$audioSuffix"
                } else {
                    try {
                        onMilestone("before_llm_init_GPU")
                        val gpuCfg = EngineConfig(
                            modelPath = key.modelPath,
                            backend = Backend.GPU(),
                            audioBackend = if (key.enableAudioCpu) Backend.CPU() else null,
                            maxNumTokens = key.maxNumTokens,
                            cacheDir = cacheDir.absolutePath,
                        )
                        // Never call close() if initialize() throws (LiteRT-LM contract)
                        Engine(gpuCfg).also {
                            it.initialize()
                            gpuHealth?.markGpuInitSucceeded(key.modelPath)
                        } to "GPU (OpenCL)$audioSuffix"
                    } catch (ce: CancellationException) {
                        gpuHealth?.clearInFlightMarker()
                        throw ce
                    } catch (t: Throwable) {
                        if (t is java.io.IOException) gpuHealth?.clearInFlightMarker() else gpuHealth?.markGpuInitFailed()
                        onMilestone("before_llm_init_CPU")
                        val cpuCfg = EngineConfig(
                            modelPath = key.modelPath,
                            backend = Backend.CPU(),
                            audioBackend = if (key.enableAudioCpu) Backend.CPU() else null,
                            maxNumTokens = key.maxNumTokens,
                            cacheDir = cacheDir.absolutePath,
                        )
                        Engine(cpuCfg).also { it.initialize() } to "CPU (XNNPACK)$audioSuffix"
                    }
                }
            } else {
                onMilestone("before_llm_init_CPU")
                val cpuCfg = EngineConfig(
                    modelPath = key.modelPath,
                    backend = Backend.CPU(),
                    audioBackend = if (key.enableAudioCpu) Backend.CPU() else null,
                    maxNumTokens = key.maxNumTokens,
                    cacheDir = cacheDir.absolutePath,
                )
                Engine(cpuCfg).also { it.initialize() } to "CPU (XNNPACK)$audioSuffix"
            }
            val initMs = (System.nanoTime() - initStartNs) / 1_000_000L
            engine = created
            currentKey = key
            activeBackendLabel = label
            com.substream.browser.model.AiTrace.holderState = "READY($label)"
            com.substream.browser.model.AiTrace.holderInits.incrementAndGet()
            com.substream.browser.model.AiTrace.recordEvent("LLM", "LLM_INIT", durMs = initMs, kv = "backend=$label,model=${File(key.modelPath).name}")
            onMilestone("after_llm_init_${if (label.startsWith("GPU")) "GPU" else "CPU"}")
            created
        }
    }

    private suspend fun closeEngineLocked(reason: String) {
        val toClose = engine ?: return
        engine = null
        currentKey = null
        activeBackendLabel = "Idle"
        com.substream.browser.model.AiTrace.holderState = "IDLE"
        com.substream.browser.model.AiTrace.holderOwner = "none"
        com.substream.browser.model.AiTrace.holderEvicts.incrementAndGet()
        withContext(NonCancellable + engineDispatcher) {
            onMilestone("before_llm_close_$reason")
            if (toClose.isInitialized()) runCatching { toClose.close() }
            com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.IDLE)
            onMilestone("after_llm_close_$reason")
        }
    }

    private fun scheduleIdleEviction(delayMs: Long) {
        idleEvictJob?.cancel()
        if (delayMs <= 0L) return
        idleEvictJob = holderScope.launch {
            delay(delayMs)
            leaseMutex.withLock {
                if (activeJob.get() == null) closeEngineLocked("idle_timeout")
            }
        }
    }

    inner class LlmLease(val owner: String, private val engine: Engine) {
        suspend fun runTurn(
            config: ConversationConfig,
            contents: Contents,
            maxOutputToken: Int? = null,
            thinkingConfig: ThinkingConfig? = null,
            repetitionPenaltyConfig: com.google.ai.edge.litertlm.RepetitionPenaltyConfig? = null,
            noRepeatNgramConfig: com.google.ai.edge.litertlm.NoRepeatNgramConfig? = null,
        ): String = withContext(engineDispatcher) {
            val conv = engine.createConversation(config)
            activeConversation.set(conv)
            val sb = StringBuilder()
            try {
                conv.sendMessageStream(
                    contents = contents,
                    repetitionPenaltyConfig = repetitionPenaltyConfig,
                    noRepeatNgramConfig = noRepeatNgramConfig,
                    maxOutputToken = maxOutputToken,
                    thinkingConfig = thinkingConfig,
                ).collect { chunk ->
                    currentCoroutineContext().ensureActive()
                    sb.append(chunk.toString())
                }
                sb.toString()
            } catch (ce: CancellationException) {
                runCatching { conv.cancelProcess() }
                throw ce
            } finally {
                activeConversation.compareAndSet(conv, null)
                withContext(NonCancellable) {
                    runCatching { conv.close() }
                }
            }
        }
    }
}
