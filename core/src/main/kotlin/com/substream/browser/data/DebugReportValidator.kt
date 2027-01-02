package com.substream.browser.data

import kotlin.math.abs

/**
 * Deterministic pure-Kotlin forensic validator for `substream_debug_report.txt`.
 * Powers `:cli validate-report <report.txt>` to catch FD leaks, sanitizer bugs,
 * off-by-one torrent generations, silent 0x0 playback failures, and logcat spam automatically.
 */
object DebugReportValidator {

    enum class Severity { INFO, WARN, ERROR }

    data class Finding(
        val id: String,
        val severity: Severity,
        val message: String,
        val evidence: String,
    )

    data class Result(val findings: List<Finding>) {
        val errorCount: Int get() = findings.count { it.severity == Severity.ERROR }
        val warnCount: Int get() = findings.count { it.severity == Severity.WARN }
        val passed: Boolean get() = errorCount == 0
    }

    private const val FD_WARN_THRESHOLD = 512
    private const val FD_ERROR_THRESHOLD = 1024
    private const val DMABUF_WARN_THRESHOLD = 64
    private const val DMABUF_ERROR_THRESHOLD = 128
    private const val FD_SNAPSHOT_DRIFT_MAX = 16

    fun validate(reportText: String): Result {
        val lines = reportText.lines()
        val out = mutableListOf<Finding>()

        checkFdBudgetAndDrift(lines, out)
        checkRuntimeHealthBaseline(lines, out)
        checkSanitizerIntegrity(lines, out)
        checkCausalTraceIntegrity(lines, out)
        checkTorrentLifecycleConsistency(lines, out)
        checkPlaybackAndAudioConsistency(lines, out)
        checkTranslationAndAiConsistency(lines, out)
        checkOcrSafetyGuardrails(lines, out)
        checkLogcatHealth(lines, out)
        checkPerfZeroRamAndThreads(lines, out)
        checkAiConfigDrift(lines, out)
        checkLiteRtAndOpenClHealth(lines, out)
        checkLabQualityAndEvents(lines, out)
        checkWorkflowPlanInvariants(lines, out)
        checkVerdictAccuracy(lines, out)

        return Result(out)
    }

    private fun checkFdBudgetAndDrift(lines: List<String>, out: MutableList<Finding>) {
        val verdictFds = Regex("""FDs=(\d+)""").find(lines.firstOrNull { it.startsWith("Verdict:") }.orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()
        val healthFds = Regex("""FDs:\s+(\d+)\s*→\s*(\d+)""").find(lines.firstOrNull { it.startsWith("Runtime Health:") }.orEmpty())
            ?.groupValues?.get(2)?.toIntOrNull()
        val deviceFds = Regex("""FDs=(\d+)""").find(lines.firstOrNull { it.startsWith("Device:") }.orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()
        val effectiveFds = verdictFds ?: healthFds ?: deviceFds
        val bucketLine = lines.firstOrNull { it.startsWith("FD Buckets:") }.orEmpty()

        val sock = Regex("""sock=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull()
        val dmabuf = Regex("""dmabuf=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull()
        val grallocMemfd = Regex("""gralloc_memfd=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val grallocExtra = Regex("""gralloc_extra=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val syncFence = Regex("""sync=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val ashmem = Regex("""ashmem=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val pipe = Regex("""pipe=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull()
        val file = Regex("""file=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull()
        val other = Regex("""other=(\d+)""").find(bucketLine)?.groupValues?.get(1)?.toIntOrNull()

        if (effectiveFds != null) {
            when {
                effectiveFds > FD_ERROR_THRESHOLD -> out += Finding(
                    "FD_CRITICAL", Severity.ERROR,
                    "Open FD count exceeds safe threshold ($FD_ERROR_THRESHOLD); risk of fd_set corruption/EMFILE.",
                    "FDs=$effectiveFds ($bucketLine)",
                )
                effectiveFds > FD_WARN_THRESHOLD -> out += Finding(
                    "FD_HIGH", Severity.WARN,
                    "Open FD count exceeds warning threshold ($FD_WARN_THRESHOLD).",
                    "FDs=$effectiveFds",
                )
            }
        }
        if (dmabuf != null) {
            when {
                dmabuf > DMABUF_ERROR_THRESHOLD -> out += Finding(
                    "DMABUF_LEAK", Severity.ERROR,
                    "Excessive dmabuf FDs; check SurfaceView/ImageReader/MediaCodec/OpenCL buffer release.",
                    "dmabuf=$dmabuf",
                )
                dmabuf > DMABUF_WARN_THRESHOLD -> out += Finding(
                    "DMABUF_HIGH", Severity.WARN,
                    "Elevated dmabuf FD count.",
                    "dmabuf=$dmabuf",
                )
            }
        }
        if (verdictFds != null && sock != null && dmabuf != null && pipe != null && file != null && other != null) {
            val sum = sock + dmabuf + grallocMemfd + grallocExtra + syncFence + ashmem + pipe + file + other
            val maxDrift = listOfNotNull(
                abs(verdictFds - sum),
                healthFds?.let { abs(verdictFds - it) },
            ).maxOrNull() ?: 0
            if (maxDrift > FD_SNAPSHOT_DRIFT_MAX || (healthFds != null && healthFds != verdictFds)) {
                out += Finding(
                    "FD_SNAPSHOT_DRIFT", Severity.WARN,
                    "FD counts disagree across sections; take one atomic snapshot per report.",
                    "verdict=$verdictFds bucketsSum=$sum health=$healthFds",
                )
            }
        }
    }

    private fun checkRuntimeHealthBaseline(lines: List<String>, out: MutableList<Finding>) {
        val health = lines.firstOrNull { it.startsWith("Runtime Health:") } ?: return
        val deltas = Regex("""\(([+-]?\d+)\)""").findAll(health).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        val hasEvents = lines.any { it.startsWith("#EVT") } && lines.count { Regex("""^\d+\|""").containsMatchIn(it) } > 5
        if (hasEvents && deltas.size >= 4 && deltas.all { it == 0 }) {
            out += Finding(
                "RUNTIME_HEALTH_NO_BASELINE", Severity.WARN,
                "All Runtime Health deltas are (+0) despite active session events.",
                health,
            )
        }
    }

    private fun checkSanitizerIntegrity(lines: List<String>, out: MutableList<Finding>) {
        val corruptedTs = lines.count { it.trimStart().startsWith("[hidden-ip] ") }
        if (corruptedTs > 0) {
            out += Finding(
                "SANITIZER_TIMESTAMP_CORRUPTED", Severity.ERROR,
                "LogSanitizer replaced log timestamps with [hidden-ip].",
                "affectedLines=$corruptedTs",
            )
        }
        val leakedKey = lines.firstOrNull {
            Regex("""TORRENT_HTTP_OPEN.*key=(?!\[hidden-)[0-9a-fA-F]{6,}""").containsMatchIn(it)
        }
        if (leakedKey != null) {
            out += Finding(
                "SANITIZER_TORRENT_KEY_LEAK", Severity.ERROR,
                "Unredacted hex torrent proxy key leaked in TORRENT_HTTP_OPEN.",
                leakedKey.trim(),
            )
        }
    }

    private fun checkCausalTraceIntegrity(lines: List<String>, out: MutableList<Finding>) {
        val evtRows = lines.filter { Regex("""^\d+\|\d+:\d+\|""").containsMatchIn(it) }
        if (evtRows.isEmpty()) return
        val parsed = evtRows.map { it.split('|') }.filter { it.size >= 6 }
        val allZeroSidGen = parsed.all { it[1] == "0:0" }
        val hasKvGen = parsed.any { Regex("""\bgen=[1-9]\d*""").containsMatchIn(it[5]) }
        if (allZeroSidGen && hasKvGen) {
            out += Finding(
                "CAUSAL_TRACE_ZERO_GEN", Severity.WARN,
                "All #EVT rows have sid:gen=0:0 even though non-zero generations exist in kv.",
                "rows=${parsed.size}",
            )
        }
        if (parsed.size >= 5 && parsed.all { it[4] == "0" }) {
            out += Finding(
                "CAUSAL_TRACE_ZERO_DUR", Severity.INFO,
                "Every #EVT row records dur=0; add span timings for key operations.",
                "rows=${parsed.size}",
            )
        }
    }

    private fun checkTorrentLifecycleConsistency(lines: List<String>, out: MutableList<Finding>) {
        val evtRows = lines.filter { Regex("""^\d+\|\d+:\d+\|TORRENT\|""").containsMatchIn(it) }.map { it.split('|') }
        for (i in 0 until evtRows.size - 1) {
            val cur = evtRows[i]
            val next = evtRows[i + 1]
            if (cur.size >= 6 && next.size >= 6 && cur[3] == "TORRENT_STOP" && next[3] == "TORRENT_OPEN") {
                val stopGen = Regex("""gen=(\d+)""").find(cur[5])?.groupValues?.get(1)
                val openGen = Regex("""gen=(\d+)""").find(next[5])?.groupValues?.get(1)
                if (stopGen != null && stopGen == openGen) {
                    out += Finding(
                        "TORRENT_STOP_GEN_OFF_BY_ONE", Severity.WARN,
                        "TORRENT_STOP logged the incoming generation ($stopGen) instead of the stopping generation.",
                        "${cur[3]}(${cur[5]}) -> ${next[3]}(${next[5]})",
                    )
                    break
                }
            }
        }
        val lastOp = evtRows.lastOrNull()?.getOrNull(3)
        val playing = lines.firstOrNull { it.contains("playing=true") }
        val torrentLine = lines.firstOrNull { it.startsWith("Torrent:") }
        val hadProxy = lines.any { it.contains("LINK_TORRENT_TO_REPO") && it.contains("proxy=true") }
        if (lastOp == "TORRENT_STOP" && playing != null && hadProxy &&
            torrentLine?.substringAfter("Torrent:")?.trim().isNullOrEmpty()
        ) {
            out += Finding(
                "TORRENT_STOPPED_WHILE_PLAYING", Severity.ERROR,
                "Torrent engine stopped while a torrent-backed video is still marked playing=true.",
                "lastOp=$lastOp | ${playing.trim()}",
            )
        }
        val stuck = lines.firstOrNull {
            it.contains("TORRENT_WAIT") && it.contains("head=true") &&
                it.contains("tail=true") && it.contains("container=false")
        }
        if (stuck != null) {
            out += Finding(
                "TORRENT_CONTAINER_PROBE_STUCK", Severity.WARN,
                "TORRENT_WAIT had head=true and tail=true yet container=false.",
                stuck.trim(),
            )
        }
    }

    private fun checkPlaybackAndAudioConsistency(lines: List<String>, out: MutableList<Finding>) {
        val zeroDim = lines.firstOrNull { it.contains("PLAYER_READY: 0x0") }
        if (zeroDim != null) {
            out += Finding(
                "PLAYER_READY_ZERO_DIMENSIONS", Severity.ERROR,
                "PLAYER_READY reported 0x0 video dimensions.",
                zeroDim.trim(),
            )
        }
        val playing = lines.firstOrNull { it.contains("playing=true") }.orEmpty()
        val decoders = lines.firstOrNull { it.startsWith("Decoders:") }.orEmpty()
        val hasAudio = Regex("""\bA=\S+""").containsMatchIn(decoders) && !decoders.contains("A=none")
        if (playing.contains("audio=false") && hasAudio) {
            out += Finding(
                "AUDIO_FLAG_MISMATCH", Severity.WARN,
                "Playing media item reports audio=false while an active audio decoder is running.",
                "${playing.trim()} vs $decoders",
            )
        }
    }

    private fun checkTranslationAndAiConsistency(lines: List<String>, out: MutableList<Finding>) {
        val coord = lines.firstOrNull { it.startsWith("Coordinator:") }.orEmpty()
        val count = Regex("""Auto-translated\s+(\d+)\s*/""").find(coord)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val aiStatus = lines.firstOrNull { it.startsWith("AI Status:") }.orEmpty()
        val hasTransDone = lines.any { it.contains("TRANS_DONE") || it.contains("TRANS_FALLBACK") }
        if (count > 0 && aiStatus.contains("ok=0/0") && !hasTransDone) {
            out += Finding(
                "TRANSLATION_ENGINE_UNATTRIBUTED", Severity.WARN,
                "Translated $count cues while LLM shows ok=0/0 and no TRANS_DONE/TRANS_FALLBACK event explains which engine ran.",
                "$coord | $aiStatus",
            )
        }
    }

    private fun checkOcrSafetyGuardrails(lines: List<String>, out: MutableList<Finding>) {
        val sub = lines.firstOrNull { it.startsWith("Settings (Sub/Trans):") }.orEmpty()
        val ocr = lines.firstOrNull { it.startsWith("Settings (OCR Tuning):") }.orEmpty()
        if (sub.contains("ocrOn=true") && ocr.isNotEmpty()) {
            val gap = Regex("""gap=(\d+)ms""").find(ocr)?.groupValues?.get(1)?.toIntOrNull()
            val conf = Regex("""conf=(\d+)%""").find(ocr)?.groupValues?.get(1)?.toIntOrNull()
            if (gap == 0 || conf == 0) {
                out += Finding(
                    "OCR_UNBOUNDED_DEFAULTS", Severity.WARN,
                    "OCR is enabled with gap=0ms and/or conf=0%, risking GPU/dmabuf thrash.",
                    ocr,
                )
            }
        }
    }

    private fun checkLogcatHealth(lines: List<String>, out: MutableList<Finding>) {
        val idx = lines.indexOfFirst { it.startsWith("=== App Logcat") }
        if (idx == -1) return
        val logcat = lines.drop(idx + 1).filter { it.isNotBlank() }
        val first = logcat.firstOrNull { !it.startsWith("---") }.orEmpty()
        if (first.isNotEmpty() && !Regex("""^\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3}\s+[VDIWEFA]/""").containsMatchIn(first)) {
            out += Finding(
                "LOGCAT_TRUNCATED_HEAD", Severity.INFO,
                "First App Logcat line is cut mid-token; trim logcat buffer at newline boundaries.",
                first.take(80),
            )
        }
        val blast = logcat.count { it.contains("E/BLASTBufferQueue") && it.contains("rejecting buffer") }
        if (blast > 0) {
            out += Finding(
                "BLAST_BUFFER_REJECTED", Severity.ERROR,
                "SurfaceView/BLASTBufferQueue rejected $blast buffers during resize storm.",
                logcat.first { it.contains("E/BLASTBufferQueue") },
            )
        }
        val flowCtrl = logcat.firstOrNull { it.contains("LOG_FLOWCTRL") && it.contains("DROPPED") }
        if (flowCtrl != null) {
            out += Finding(
                "LOGCAT_QUOTA_DROPPED", Severity.WARN,
                "Logcat hit process quota and dropped rows; filter noisy vendor/SurfaceView tags.",
                flowCtrl,
            )
        }
    }

    private fun checkVerdictAccuracy(lines: List<String>, out: MutableList<Finding>) {
        val verdict = lines.firstOrNull { it.startsWith("Verdict:") }.orEmpty()
        val reportedErrs = Regex("""errs=(\d+)""").find(verdict)?.groupValues?.get(1)?.toIntOrNull()
        val detectedErrors = out.count { it.severity == Severity.ERROR }
        if (reportedErrs == 0 && detectedErrors > 0) {
            out += Finding(
                "VERDICT_UNDERREPORTED_ERRORS", Severity.WARN,
                "Report header claimed errs=0 despite $detectedErrors ERROR-level findings in the report.",
                verdict,
            )
        }
    }

    private fun checkPerfZeroRamAndThreads(lines: List<String>, out: MutableList<Finding>) {
        val perf = lines.firstOrNull { it.startsWith("Perf:") }.orEmpty()
        val health = lines.firstOrNull { it.startsWith("Runtime Health:") }.orEmpty()
        val device = lines.firstOrNull { it.startsWith("Device:") }.orEmpty()
        val appRam = Regex("""AppRAM=(\d+)MB""").find(perf)?.groupValues?.get(1)?.toIntOrNull()
        val freeRam = Regex("""FreeRAM=(\d+)MB""").find(perf)?.groupValues?.get(1)?.toIntOrNull()
        val nativeRam = Regex("""Native:\s+\d+\s*→\s*(\d+)\s*MB""").find(health)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if ((appRam == 0 || freeRam == 0) && nativeRam > 0) {
            out += Finding(
                "PERF_ZERO_RAM", Severity.ERROR,
                "Perf/Verdict reports 0MB RAM while Runtime Health shows ${nativeRam}MB native RAM.",
                "$perf | $health",
            )
        } else if (appRam != null && nativeRam > appRam + 32) {
            out += Finding(
                "MEMORY_ACCOUNTING_MISMATCH", Severity.WARN,
                "Perf AppRAM (${appRam}MB) is lower than Runtime Health Native (${nativeRam}MB).",
                "$perf | $health",
            )
        }
        val hidlBad = lines.firstOrNull { it.contains("@1.[hidden-ip]") }
        if (hidlBad != null) {
            out += Finding(
                "SANITIZER_HIDL_CORRUPTED", Severity.ERROR,
                "LogSanitizer corrupted a HIDL version string as [hidden-ip].",
                hidlBad.trim(),
            )
        }
        val rebufZero = lines.firstOrNull { Regex("""Rebuf=[1-9]\d*\s*\(0ms\)""").containsMatchIn(it) }
        if (rebufZero != null) {
            out += Finding(
                "REBUF_ZERO_DURATION", Severity.WARN,
                "Rebuffer counter incremented with 0ms duration.",
                rebufZero.trim(),
            )
        }
        val osThreads = Regex("""Threads=(\d+)""").find(device)?.groupValues?.get(1)?.toIntOrNull()
        val healthPeak = Regex("""Thread:.*?peak\s+(\d+)""").find(health)?.groupValues?.get(1)?.toIntOrNull()
        if (osThreads != null && healthPeak != null && osThreads > healthPeak) {
            out += Finding(
                "THREAD_SOURCE_MISMATCH", Severity.WARN,
                "Device Threads ($osThreads) exceeds Runtime Health peak ($healthPeak); unify on /proc/self/status Threads.",
                "device=$osThreads healthPeak=$healthPeak",
            )
        }
    }

    private fun checkAiConfigDrift(lines: List<String>, out: MutableList<Finding>) {
        val resolved = lines.firstOrNull { it.startsWith("Resolved AI Tuning") } ?: return
        val resMaxTok = Regex("""LLM\([^)]*maxTok=(\d+)""").find(resolved)?.groupValues?.get(1)?.toIntOrNull()
        val resCtx = Regex("""LLM\([^)]*ctx=(\d+)""").find(resolved)?.groupValues?.get(1)?.toIntOrNull()
        val resWin = Regex("""Whisper\([^)]*win=(\d+)s""").find(resolved)?.groupValues?.get(1)?.toIntOrNull()
        val llmIdx = lines.indexOfFirst { it.startsWith("[LLM Translate Lab]") }
        if (llmIdx != -1) {
            val params = lines.drop(llmIdx + 1).firstOrNull { it.startsWith("Params:") }.orEmpty()
            val labMaxTok = Regex("""maxTok=(\d+)""").find(params)?.groupValues?.get(1)?.toIntOrNull()
            val labCtx = Regex("""ctxLines=(\d+)""").find(params)?.groupValues?.get(1)?.toIntOrNull()
            if ((resMaxTok != null && labMaxTok != null && labMaxTok != resMaxTok) ||
                (resCtx != null && labCtx != null && labCtx != resCtx)
            ) {
                out += Finding(
                    "AI_CONFIG_DRIFT_LLM", Severity.ERROR,
                    "LLM Lab params diverge from Resolved AI Tuning.",
                    "resolved(maxTok=$resMaxTok,ctx=$resCtx) vs lab($params)",
                )
            }
        }
        val whisperIdx = lines.indexOfFirst { it.startsWith("[Sound-to-Sub Lab]") }
        if (whisperIdx != -1) {
            val params = lines.drop(whisperIdx + 1).take(4).firstOrNull { it.startsWith("Params:") }.orEmpty()
            val labWin = Regex("""win=(\d+)s""").find(params)?.groupValues?.get(1)?.toIntOrNull()
            if (resWin != null && labWin != null && labWin != resWin) {
                out += Finding(
                    "AI_CONFIG_DRIFT_WHISPER", Severity.ERROR,
                    "Whisper Lab window (${labWin}s) diverges from Resolved AI Tuning (${resWin}s).",
                    "resolved(win=${resWin}s) vs lab($params)",
                )
            }
        }
    }

    private fun checkLiteRtAndOpenClHealth(lines: List<String>, out: MutableList<Finding>) {
        val aiStatus = lines.firstOrNull { it.startsWith("AI Status:") }.orEmpty()
        val lastMs = Regex("""LLM=\[[^\]]*last=(\d+)ms""").find(aiStatus)?.groupValues?.get(1)?.toIntOrNull()
        if (lastMs != null && lastMs > 5000) {
            out += Finding(
                "LLM_LATENCY_BUDGET", Severity.WARN,
                "LLM inference took ${lastMs}ms (>5000ms budget); check OpenCL cache & lazy graph compiles.",
                aiStatus,
            )
        }
        val openClInits = lines.filter { it.contains("Initializing OpenCL-based API from graph") }
        if (openClInits.size >= 2) {
            out += Finding(
                "LITERT_MID_RUN_COMPILE", Severity.WARN,
                "LiteRT-LM initialized ${openClInits.size} OpenCL graphs; warmup missed inference subgraphs or cacheDir unset.",
                openClInits.last().trim(),
            )
        }
        val melWarn = lines.firstOrNull { it.contains("mel_filterbank.cc") && it.contains("Missing ") }
        if (melWarn != null && lines.none { it.contains("AUDIO_MODE") }) {
            out += Finding(
                "LITERT_AUDIO_TOWER_UNUSED", Severity.WARN,
                "LiteRT-LM initialized its multimodal mel_filterbank audio frontend during text translation.",
                melWarn.trim(),
            )
        }
    }

    private fun checkLabQualityAndEvents(lines: List<String>, out: MutableList<Finding>) {
        if (lines.none { it.startsWith("=== AI Debug Lab ===") }) return
        val whisperIdx = lines.indexOfFirst { it.startsWith("[Sound-to-Sub Lab]") }
        if (whisperIdx != -1) {
            val section = lines.drop(whisperIdx + 1).takeWhile { !it.startsWith("[") && !it.startsWith("#EVT") }
            val cueMatch = section.firstNotNullOfOrNull { Regex("""\[(\d+)\.\.(\d+)ms\]\s+(.+)""").find(it) }
            if (cueMatch != null) {
                val durMs = cueMatch.groupValues[2].toInt() - cueMatch.groupValues[1].toInt()
                val textLen = cueMatch.groupValues[3].length
                if (durMs > 7000 || textLen > 90) {
                    out += Finding(
                        "WHISPER_CUE_TOO_LONG", Severity.WARN,
                        "Whisper lab emitted an unsplit subtitle cue (${durMs}ms, ${textLen} chars).",
                        cueMatch.value,
                    )
                }
            }
            val lastEvents = lines.firstOrNull { it.startsWith("AI Last Events:") }.orEmpty()
            if (lastEvents.contains("Whisper=[idle]")) {
                out += Finding(
                    "WHISPER_EVENT_DESYNC", Severity.WARN,
                    "Sound-to-Sub Lab ran, but AI Last Events still reports Whisper=[idle].",
                    lastEvents,
                )
            }
        }
        val ocrIdx = lines.indexOfFirst { it.startsWith("[OCR Lab]") }
        if (ocrIdx != -1) {
            val header = lines[ocrIdx]
            val section = lines.drop(ocrIdx + 1).takeWhile { !it.startsWith("[") && !it.startsWith("#EVT") }
            val dims = Regex("""(\d+)x(\d+)->(\d+)x(\d+)""").find(header)
            val params = section.firstOrNull { it.startsWith("Params:") }.orEmpty()
            val maxW = Regex("""maxW=(\d+)""").find(params)?.groupValues?.get(1)?.toIntOrNull()
            if (dims != null && maxW != null && params.contains("up=true")) {
                val inW = dims.groupValues[1].toInt()
                val outW = dims.groupValues[3].toInt()
                if (inW < maxW && outW == inW) {
                    out += Finding(
                        "OCR_UPSCALE_NOOP", Severity.WARN,
                        "OCR up=true with width $inW < maxW=$maxW produced no upscaling.",
                        header,
                    )
                }
            }
            val expected = section.firstOrNull { it.startsWith("Expected:") }?.removePrefix("Expected:")?.trim()
            val cleaned = section.firstOrNull { it.startsWith("Cleaned:") }?.removePrefix("Cleaned:")?.trim()
            if (!expected.isNullOrEmpty() && !cleaned.isNullOrEmpty()) {
                val cer = levenshtein(expected, cleaned).toDouble() / expected.length
                if (cer > 0.01) {
                    out += Finding(
                        "OCR_LAB_CER_NONZERO", Severity.INFO,
                        "OCR Lab Cleaned output differs from Expected (CER=${"%.1f".format(cer * 100)}%).",
                        "expected='$expected' cleaned='$cleaned'",
                    )
                }
            }
        }
        val evtSection = lines.dropWhile { !it.startsWith("#EVT") }.takeWhile { !it.startsWith("Logs:") }
        if (evtSection.none { it.contains("LLM_LAB") || it.contains("WHISPER_LAB") || it.contains("OCR_LAB") }) {
            out += Finding(
                "LAB_EVENTS_MISSING", Severity.WARN,
                "AI Debug Lab executed, but no LLM_LAB / WHISPER_LAB / OCR_LAB events were written to #EVT.",
                "evtRows=${(evtSection.size - 1).coerceAtLeast(0)}",
            )
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = temp
            }
        }
        return dp[b.length]
    }

    private fun checkWorkflowPlanInvariants(lines: List<String>, out: MutableList<Finding>) {
        // 1. Logcat Flood Detector (> 5 identical tag/message lines)
        val lcIdx = lines.indexOfFirst { it.startsWith("=== App Logcat") }
        if (lcIdx != -1) {
            val stripTsRe = Regex("""^\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3}\s+""")
            val counts = LinkedHashMap<String, Int>()
            for (raw in lines.drop(lcIdx + 1)) {
                val t = raw.trim()
                if (t.isEmpty()) continue
                val key = stripTsRe.replace(t, "").replace(Regex("""\[x\d+]$"""), "").trim()
                counts[key] = (counts[key] ?: 0) + 1
            }
            counts.entries.firstOrNull { it.value > 5 }?.let { (msg, n) ->
                out += Finding(
                    "LOGCAT_FLOOD",
                    if (msg.startsWith("E/")) Severity.ERROR else Severity.WARN,
                    "Logcat line repeated $n times (>5 flood threshold); deduplicate or stop the churn source.",
                    "[x$n] ${msg.take(120)}",
                )
            }
        }
        // 2. Teardown Leak Gate across before_llm_init milestones
        val hasLab = lines.any { it.contains("WHISPER_LAB") || it.contains("OCR_LAB") || it.contains("OCR_INIT") }
        val soakAfter = lines.flatMap { it.split('|') }.filter { it.contains("at=after_llm_close_soak_cycle_") }
        val beforeInits = lines.flatMap { it.split('|') }.filter { it.contains("at=before_llm_init") }
        val leakPair = if (hasLab && soakAfter.size >= 2) soakAfter.first() to soakAfter.last()
            else if (!hasLab && beforeInits.size >= 2) beforeInits.first() to beforeInits.last() else null
        if (leakPair != null) {
            fun num(line: String, k: String) = Regex("""\b$k=(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()
            val (a, b) = leakPair
            val dDma = (num(b, "dma") ?: 0) - (num(a, "dma") ?: 0)
            val dNat = (num(b, "nat") ?: 0) - (num(a, "nat") ?: 0)
            val dFile = (num(b, "file") ?: 0) - (num(a, "file") ?: 0)
            if (dDma > 10 || dNat > 15 || dFile > 5) {
                out += Finding(
                    "LLM_TEARDOWN_LEAK", Severity.ERROR,
                    "Resources grew across LLM re-inits (Δdma=$dDma, Δfile=$dFile, Δnat=${dNat}MB).",
                    "${a.trim()} -> ${b.trim()}",
                )
            }
        }
        // 3. Redundant LLM_INIT within 5 min + 4. Post-cancel LLM_WINDOW output
        val evtRows = lines.filter { Regex("""^\d+\|\d+:\d+\|""").containsMatchIn(it) }.map { it.split('|') }.filter { it.size >= 6 }
        val initTs = evtRows.filter { it[3] == "LLM_INIT" && it[5].contains("ready") }.mapNotNull { it[0].toLongOrNull() }
        if (initTs.size >= 2 && (initTs.last() - initTs.first()) < 300_000L) {
            out += Finding(
                "LLM_REDUNDANT_INIT", Severity.WARN,
                "Multiple LLM_INIT cycles (${initTs.size}) within 5 min (${(initTs.last() - initTs.first()) / 1000}s).",
                "count=${initTs.size}",
            )
        }
        val cancelRows = evtRows.filter { it[3] == "TRANS_CANCEL" }.mapNotNull { it[0].toLongOrNull() }
        for (cTs in cancelRows) {
            val lateOk = evtRows.firstOrNull { row ->
                val ts = row[0].toLongOrNull() ?: return@firstOrNull false
                row[3] == "LLM_WINDOW" && row[5].contains("ok ") && ts > cTs && ts - cTs < 10_000L
            }
            if (lateOk != null) {
                out += Finding(
                    "LLM_POST_CANCEL_OUTPUT", Severity.WARN,
                    "LLM_WINDOW ok emitted after TRANS_CANCEL (stale inference not aborted/discarded).",
                    lateOk.joinToString("|"),
                )
                break
            }
        }
        // 5. Buffer Cap Compliance (front + back <= autoBuf)
        val bp = lines.firstOrNull { it.startsWith("Settings (Browser/Player):") }.orEmpty()
        val pol = lines.firstOrNull { it.startsWith("Buffer Policy:") }.orEmpty()
        val cap = Regex("""autoBuf=true\((\d+)s\)""").find(bp)?.groupValues?.get(1)?.toIntOrNull()
        val front = Regex("""front=(\d+)s""").find(pol)?.groupValues?.get(1)?.toIntOrNull()
        val back = Regex("""back=(\d+)s""").find(pol)?.groupValues?.get(1)?.toIntOrNull()
        if (cap != null && front != null && back != null && front + back > cap) {
            out += Finding("BUFFER_CAP_EXCEEDED", Severity.ERROR, "Buffer Policy total (${front + back}s = ${front}s+${back}s) exceeds autoBuf cap (${cap}s).", pol)
        }
        // 6. SPA Rescan Storm / pre-port rescan
        lines.firstOrNull { it.contains("Rescan requested (port=false") }?.let {
            out += Finding("RESCAN_BEFORE_PORT", Severity.WARN, "Rescan requested before native GeckoView port connected.", it.trim())
        }
        val rescanTimes = lines.filter { it.contains("RESCAN_COMPLETE") && !it.contains("EXT[") }.mapNotNull {
            Regex("""\[(\d{2}):(\d{2}):(\d{2})]""").find(it)?.let { m -> m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt() }
        }
        for (i in 0 until rescanTimes.size - 2) {
            if (rescanTimes[i + 2] - rescanTimes[i] <= 1) {
                out += Finding("SPA_RESCAN_STORM", Severity.WARN, "More than 2 RESCAN_COMPLETE events fired within ~1s (multi-iframe SPA storm).", "totalRescans=${rescanTimes.size}")
                break
            }
        }
        // 7. Static session/generation check in CausalTraceRing
        if (evtRows.size >= 2 && evtRows.all { it[1] == "0:0" }) {
            out += Finding("STATIC_SESSION_GEN", Severity.WARN, "All #EVT rows have sid:gen=0:0 (session/generation counter not advancing).", "events=${evtRows.size}")
        }
        DebugReportExtendedRules.check(lines, evtRows, out)
    }
}
