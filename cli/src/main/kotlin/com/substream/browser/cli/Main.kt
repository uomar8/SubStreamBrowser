package com.substream.browser.cli

import com.substream.browser.browser.GeckoTabLifecycle
import com.substream.browser.browser.PendingPromptToken
import com.substream.browser.data.DebugReportAnalyzer
import com.substream.browser.data.HttpRangeParser
import com.substream.browser.data.InputSecurityGuard
import com.substream.browser.data.LogSanitizer
import com.substream.browser.data.PlaybackHeaderPolicy
import com.substream.browser.data.RangeParseResult
import com.substream.browser.data.TorrentStreamHelpers
import com.substream.browser.model.SessionGeneration
import com.substream.browser.model.SubtitleCue
import com.substream.browser.player.AdaptiveBufferController
import com.substream.browser.player.CastHlsRewriter
import com.substream.browser.player.CoveredIntervals
import com.substream.browser.player.NetworkProbeResult
import com.substream.browser.player.PipelineMath
import com.substream.browser.player.PlannerStatistics
import com.substream.browser.player.ThermalGovernor
import com.substream.browser.player.ThermalTier
import com.substream.browser.player.vad.Tier1DspGate
import com.substream.browser.subtitle.LlmBatchOutputParser
import com.substream.browser.subtitle.OcrRoiCropper
import com.substream.browser.subtitle.SpeechVadDetector
import com.substream.browser.subtitle.SubtitleCharsetDecoder
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.VadValleyCueAligner
import com.substream.browser.subtitle.WavParser
import com.substream.browser.subtitle.WhisperCueDeduplicator
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.math.sin
import kotlin.system.exitProcess

object CliRunner {

    fun run(args: Array<String>, out: (String) -> Unit = ::println): Int {
        if (args.isEmpty()) {
            out("Usage: cli <self-test | inspect <file> | validate <dir> | sim [buffer|pipeline|vad|all] | fuzz [--seed=N] | diff-report <old.txt> <new.txt>>")
            return 2
        }
        return when (args[0]) {
            "self-test" -> runSelfTest(out)
            "inspect" -> {
                if (args.size < 2) {
                    out("FAIL inspect: missing <file>")
                    return 2
                }
                runInspect(File(args[1]), out)
            }
            "validate" -> {
                if (args.size < 2) {
                    out("FAIL validate: missing <dir>")
                    return 2
                }
                runValidate(File(args[1]), out)
            }
            "sim" -> runSim(args.getOrNull(1) ?: "all", out)
            "fuzz" -> {
                val seedArg = args.drop(1).firstOrNull { it.startsWith("--seed=") }?.removePrefix("--seed=")
                val seed = seedArg?.toLongOrNull() ?: 42L
                FuzzSuite.runAll(seed, out)
            }
            "diff-report" -> {
                if (args.size < 3) {
                    out("FAIL diff-report: usage diff-report <old.txt> <new.txt>")
                    return 2
                }
                runDiffReport(File(args[1]), File(args[2]), out)
            }
            "validate-report" -> {
                if (args.size < 2) {
                    out("FAIL validate-report: usage validate-report <report.txt> [--expect-pass|--expect-fail[=N]]")
                    return 2
                }
                runValidateReport(File(args[1]), args.drop(2), out)
            }
            else -> {
                out("FAIL unknown command: ${args[0]}")
                2
            }
        }
    }

    fun runSelfTest(out: (String) -> Unit = ::println): Int {
        var passed = 0
        var failed = 0
        fun check(name: String, block: () -> Boolean) {
            val ok = runCatching(block).getOrElse { e ->
                out("FAIL  $name (${e.javaClass.simpleName}: ${e.message})")
                false
            }
            if (ok) {
                passed++
                out("PASS  $name")
            } else {
                failed++
                out("FAIL  $name")
            }
        }

        check("LogSanitizer redacts secrets/URLs/IPs") {
            val redacted = LogSanitizer.redactUrls("GET https://example.com/v.mp4?token=abc Authorization: Bearer xyz 192.168.1.5")
            "token=abc" !in redacted && "Bearer xyz" !in redacted && "192.168.1.5" !in redacted
        }
        check("InputSecurityGuard blocks SSRF & traversal") {
            !InputSecurityGuard.isSafeWebMediaUrl("http://127.0.0.1/secret") &&
                !InputSecurityGuard.isSafeWebMediaUrl("http://0x7f.0.0.1/secret") &&
                !InputSecurityGuard.isSafeWebMediaUrl("http://[::ffff:127.0.0.1]/secret") &&
                InputSecurityGuard.isSafeWebMediaUrl("https://cdn.example.com/video.mp4")
        }
        check("HttpRangeParser parses valid & rejects invalid ranges") {
            val ok = HttpRangeParser.parseByteRange("bytes=0-99", 1000L)
            val bad = HttpRangeParser.parseByteRange("bytes=2000-3000", 1000L)
            ok is RangeParseResult.Valid && ok.start == 0L && ok.endInclusive == 99L && bad !is RangeParseResult.Valid
        }
        check("PlaybackHeaderPolicy strips cross-origin auth headers") {
            val hdrs = mapOf("Cookie" to "sid=1", "Authorization" to "Bearer t", "Referer" to "https://a.example/")
            val filtered = PlaybackHeaderPolicy.filterForRedirect("https://a.example/v.mp4", "https://b.example/v.mp4", hdrs)
            "Cookie" !in filtered && "Authorization" !in filtered && "Referer" in filtered
        }
        check("TorrentStreamHelpers blocks path traversal & infers lang") {
            val tmp = Files.createTempDirectory("substream-cli-test").toFile()
            try {
                TorrentStreamHelpers.safeTorrentChild(tmp, "../evil.mp4") == null &&
                    TorrentStreamHelpers.safeTorrentChild(tmp, "movie/en.srt") != null &&
                    TorrentStreamHelpers.inferSubLang("movie.eng.srt") == "eng"
            } finally {
                tmp.deleteRecursively()
            }
        }
        check("SessionGeneration fences stale tokens") {
            val gen = SessionGeneration()
            val t1 = gen.next()
            val t2 = gen.next()
            !gen.isCurrent(t1) && gen.isCurrent(t2)
        }
        check("GeckoTabLifecycle crash recovery & same-doc nav") {
            GeckoTabLifecycle.shouldAutoRecoverCrash(100_000L, emptyList()) &&
                !GeckoTabLifecycle.shouldAutoRecoverCrash(100_000L, listOf(95_000L, 98_000L)) &&
                GeckoTabLifecycle.isSameDocumentNavigation("https://example.com/a#1", "https://example.com/a#2")
        }
        check("PendingPromptToken resolves at most once") {
            var calls = 0
            val tok = PendingPromptToken<String>(
                completeFn = { calls++ },
                dismissFactory = { "dismissed" },
            )
            tok.confirm("ok") && !tok.dismiss() && calls == 1
        }
        check("SubtitleCleaner strips ads & lints timings") {
            val cues = listOf(
                SubtitleCue(0, 0L, 50L, "Hello world"),
                SubtitleCue(1, 2000L, 4000L, "Downloaded from OpenSubtitles.org"),
            )
            val cleaned = SubtitleCleaner.cleanCues(cues, removeAds = true)
            val (linted, _) = SubtitleCleaner.lintTimings(cleaned)
            cleaned.size == 1 && linted.size == 1
        }
        check("SubtitleCharsetDecoder handles UTF-8 BOM") {
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "مرحبا".toByteArray(StandardCharsets.UTF_8)
            SubtitleCharsetDecoder.decodeBytes(bom).contains("مرحبا")
        }
        check("LlmBatchOutputParser parses structured lines") {
            val parsed = LlmBatchOutputParser.parse("<1>مرحبا</1>\n<2>كيف حالك</2>", listOf(1, 2))
            parsed.translated[1] == "مرحبا" && parsed.translated[2] == "كيف حالك"
        }
        check("OcrRoiCropper finds non-transparent alpha bounds") {
            val w = 10; val h = 10
            val px = IntArray(w * h)
            px[5 * w + 3] = 0xFFFFFFFF.toInt()
            px[7 * w + 6] = 0xFFFFFFFF.toInt()
            val rect = OcrRoiCropper.findAlphaBounds(px, w, h)
            rect != null && rect.left <= 3 && rect.right >= 6 && rect.top <= 5 && rect.bottom >= 7
        }
        check("SpeechVadDetector separates silence vs tone") {
            val silence = ShortArray(1600)
            val tone = ShortArray(1600) { i -> (sin(i * 0.25) * 12000.0).toInt().toShort() }
            !SpeechVadDetector.assessWindow(silence).hasSpeech &&
                SpeechVadDetector.assessWindow(tone).hasSpeech
        }
        check("WhisperCueDeduplicator trims overlapping words") {
            WhisperCueDeduplicator.trimLeadingOverlap("hello world today", "world today is nice") == "is nice"
        }
        check("AdaptiveBufferController & PipelineMath return sane budgets") {
            val rec = AdaptiveBufferController.compute(
                AdaptiveBufferController.Inputs(
                    downloadSpeedBps = 5_000_000L,
                    streamBitrateBps = 2_500_000L,
                    playbackSpeed = 1.0f,
                    llmAvgMs = 450L,
                    whisperSpeedRatio = 0.5f,
                    isTranslating = true,
                    isWhisperActive = true,
                ),
            )
            rec.frontBufferSec >= 45 &&
                PipelineMath.recommendedCushionMs(0.5f) == 10_000L &&
                PipelineMath.computeBottleneck(30_000L, true, 5_000L, true, 20_000L) == "Whisper"
        }
        check("CastHlsRewriter rewrites relative segments") {
            val outM3u8 = CastHlsRewriter.rewriteHlsPlaylist(
                "#EXTM3U\n#EXTINF:6.0,\nseg0.ts\n",
                "https://cdn.example.com/live/master.m3u8",
                { resolved -> "http://127.0.0.1:8080/proxy?url=$resolved" },
            )
            outM3u8.contains("http://127.0.0.1:8080/proxy?url=https://cdn.example.com/live/seg0.ts")
        }
        check("WavParser handles LIST/INFO offset, odd pad, and streaming sentinel") {
            // Build RIFF/WAVE with odd-length JUNK chunk (5 bytes -> padded to 6) before data
            val pcmBytes = ByteArray(320) // 10ms @ 16kHz mono 16-bit
            val total = 12 + 24 + (8 + 6) + (8 + pcmBytes.size)
            val wav = ByteArray(total)
            val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            "RIFF".toByteArray().copyInto(wav, 0)
            bb.putInt(4, total - 8)
            "WAVE".toByteArray().copyInto(wav, 8)
            "fmt ".toByteArray().copyInto(wav, 12)
            bb.putInt(16, 16)
            bb.putShort(20, 1) // PCM
            bb.putShort(22, 1) // mono
            bb.putInt(24, 16_000)
            bb.putInt(28, 32_000)
            bb.putShort(32, 2)
            bb.putShort(34, 16)
            "JUNK".toByteArray().copyInto(wav, 36)
            bb.putInt(40, 5) // odd length -> padded by 1 byte
            "data".toByteArray().copyInto(wav, 50)
            bb.putInt(54, -1) // 0xFFFFFFFF streaming sentinel
            val meta = WavParser.parseHeader(wav).getOrNull() ?: return@check false
            val canonical = WavParser.buildCanonicalWav(wav, meta, 5L)
            val canonMeta = WavParser.parseHeader(canonical).getOrNull() ?: return@check false
            meta.dataOffset == 58 && meta.dataSize == pcmBytes.size &&
                canonMeta.dataOffset == 44 && canonMeta.dataSize == 160 &&
                WavParser.parseHeader(ByteArray(8)).isFailure
        }
        check("VadValleyCueAligner parses [SKIP], SRC:/TR:, and snaps monotonic cues") {
            val skip = VadValleyCueAligner.parseDualLineOutput("[SKIP]")
            val dual = VadValleyCueAligner.parseDualLineOutput("SRC: Hello world.\nTR: مرحبا | كيف حالك | اليوم؟")
            val probs = FloatArray(300) { i ->
                when (i) {
                    in 95..105, in 195..205 -> 0.02f
                    else -> 0.90f
                }
            }
            val cues = VadValleyCueAligner.align(dual.tr, 0.0, 9.6, probs)
            skip.skipped && !dual.skipped && dual.src == "Hello world." &&
                cues.size == 3 &&
                cues.zipWithNext().all { (a, b) -> a.endSec <= b.startSec + 1e-6 && a.startSec < a.endSec } &&
                cues.first().startSec == 0.0 && cues.last().endSec == 9.6
        }
        check("Tier1DspGate skips silence & low drone, keeps speech-like burst") {
            val gate = Tier1DspGate()
            val silence = FloatArray(Tier1DspGate.BLOCK_SAMPLES)
            val drone = FloatArray(Tier1DspGate.BLOCK_SAMPLES) { i -> (sin(i * 0.05) * 0.02).toFloat() }
            val speech = FloatArray(Tier1DspGate.BLOCK_SAMPLES) { i ->
                val env = if ((i / 600) % 2 == 0) 0.35 else 0.01
                (sin(i * 0.25) * env).toFloat()
            }
            gate.canSkipNeuralVad(silence) && gate.canSkipNeuralVad(drone) && !gate.canSkipNeuralVad(speech)
        }
        check("ThermalGovernor evaluates 4 tiers & dual-ceiling rule") {
            val cool = ThermalGovernor.evaluateCalibrated(0.2f, measuredRtf = 0.25)
            val warm = ThermalGovernor.evaluateCalibrated(0.80f, measuredRtf = 0.25)
            val hot = ThermalGovernor.evaluateCalibrated(0.92f, measuredRtf = 0.35)
            val crit = ThermalGovernor.evaluateCalibrated(1.02f, measuredRtf = 0.40)
            val ceil = ThermalGovernor.targetSubtitleCeilingSec(10.0, 22.0, 45.0)
            cool.tier == ThermalTier.COOL && cool.dualLineSrcEnabled &&
                warm.tier == ThermalTier.WARM && warm.dualLineSrcEnabled &&
                hot.tier == ThermalTier.HOT && hot.dualLineSrcEnabled &&
                crit.tier == ThermalTier.CRITICAL && !crit.dualLineSrcEnabled && crit.allowOverflowFallback &&
                ceil == 20.5
        }
        check("CoveredIntervals merges ranges & canonicalizes signed URLs") {
            val ci = CoveredIntervals()
            ci.markCovered(0L, 10_000L)
            ci.markCovered(10_001L, 20_000L)
            ci.markCovered(30_000L, 40_000L)
            val k1 = CoveredIntervals.canonicalMediaKey("https://cdn.example.com/a/movie.mp4?token=1&exp=99", 120_000L)
            val k2 = CoveredIntervals.canonicalMediaKey("https://cdn.example.com/a/movie.mp4?token=2&exp=88", 120_000L)
            ci.snapshot().size == 2 && ci.isCovered(15_000L) && !ci.isCovered(25_000L) &&
                ci.contiguousEndFrom(5_000L) == 20_000L && k1 == k2
        }
        check("PlannerStatistics never fabricates offline Mbps & fits 2-pt OLS") {
            val unavail = PlannerStatistics.summarizeNetworkMbps(emptyList())
            val avail = PlannerStatistics.summarizeNetworkMbps(listOf(8.0, 10.0, 12.0, 15.0, 20.0))
            val fit = PlannerStatistics.fitLatencyModel(listOf(100.0 to 1.5, 400.0 to 3.0))
            val margin = PlannerStatistics.safetyMarginSec(doubleArrayOf(0.1, -0.1, 0.2), lookaheadBins = 4, quantizationFloorSec = 0.512)
            unavail is NetworkProbeResult.Unavailable &&
                avail is NetworkProbeResult.Available && avail.lowBoundMbps in 0.01..avail.medianMbps &&
                fit != null && fit.fixedOverheadSec >= 0.99 && fit.unitsPerSec > 190.0 &&
                margin >= 0.512
        }

        check("WhisperSubtitleCache round-trips translatedLang header") {
            val tmp = Files.createTempDirectory("substream-cache-test").toFile()
            try {
                val cache = com.substream.browser.subtitle.WhisperSubtitleCache(tmp)
                val cues = listOf(SubtitleCue(0, 0L, 2000L, "Hello", translatedText = "مرحبا"))
                cache.save("vid1", "AR", cues, 2000L)
                val loaded = cache.load("vid1", "AR")
                loaded != null && loaded.coveredEndMs == 2000L && loaded.translatedLang == "ar" && loaded.cues.single().translatedText == "مرحبا"
            } finally {
                tmp.deleteRecursively()
            }
        }
        check("DebugReportValidator catches workflow invariants & STATIC_SESSION_GEN") {
            val bad = """
                Settings (Browser/Player): autoBuf=true(180s)
                Buffer Policy: front=225s back=75s
                Rescan requested (port=false)
                [12:00:00] RESCAN_COMPLETE
                [12:00:00] RESCAN_COMPLETE
                [12:00:00] RESCAN_COMPLETE
                Milestones: at=before_llm_init dma=100 file=10 nat=100 | at=before_llm_init dma=205 file=20 nat=160
                1000|0:0|0|LLM_INIT|0|ready
                5000|0:0|0|LLM_INIT|0|ready
                6000|0:0|0|TRANS_CANCEL|0|stop
                7000|0:0|0|LLM_WINDOW|100|ok 1/1
                === App Logcat (self-PID, Links Redacted) ===
                01-02 12:00:00.001 E/SurfaceViewWrapper: spam
                01-02 12:00:00.002 E/SurfaceViewWrapper: spam
                01-02 12:00:00.003 E/SurfaceViewWrapper: spam
                01-02 12:00:00.004 E/SurfaceViewWrapper: spam
                01-02 12:00:00.005 E/SurfaceViewWrapper: spam
                01-02 12:00:00.006 E/SurfaceViewWrapper: spam
            """.trimIndent()
            val ids = com.substream.browser.data.DebugReportValidator.validate(bad).findings.map { it.id }.toSet()
            setOf(
                "LOGCAT_FLOOD", "LLM_TEARDOWN_LEAK", "LLM_REDUNDANT_INIT",
                "LLM_POST_CANCEL_OUTPUT", "BUFFER_CAP_EXCEEDED", "RESCAN_BEFORE_PORT",
                "SPA_RESCAN_STORM", "STATIC_SESSION_GEN",
            ).all { it in ids }
        }
        check("AdaptiveBufferController enforces cap and <=15s resume") {
            val rec = AdaptiveBufferController.compute(
                AdaptiveBufferController.Inputs(
                    downloadSpeedBps = 1_500_000L,
                    streamBitrateBps = 2_500_000L,
                    playbackSpeed = 1.0f,
                    llmAvgMs = 4000L,
                    whisperSpeedRatio = 0.8f,
                    isTranslating = true,
                    isWhisperActive = true,
                    maxBufferCapSec = 180,
                ),
            )
            rec.frontBufferSec + rec.backBufferSec <= 180 && rec.resumeThresholdSec <= 15
        }

        out("SELF_TEST SUMMARY: passed=$passed failed=$failed")
        return if (failed == 0) 0 else 1
    }

    fun runInspect(file: File, out: (String) -> Unit = ::println): Int {
        if (!file.exists() || !file.isFile) {
            out("FAIL inspect: file not found: ${file.path}")
            return 1
        }
        val bytes = file.readBytes()
        if (file.extension.lowercase() == "wav") {
            WavParser.parseHeader(bytes).onSuccess { meta ->
                out("  WAV fmt=${meta.audioFormat} ch=${meta.channels} sr=${meta.sampleRate}Hz bits=${meta.bitsPerSample} dataOffset=${meta.dataOffset} dataSize=${meta.dataSize} dur=${meta.durationMs}ms")
            }.onFailure { err ->
                out("  WAV INVALID: ${err.message}")
                return 1
            }
            return 0
        }
        val decoded = SubtitleCharsetDecoder.decodeBytes(bytes)
        val lines = decoded.lineSequence().count()
        val hasRedacted = LogSanitizer.redactUrls(decoded) != decoded
        out("INSPECT file=${file.name} bytes=${bytes.size} lines=$lines containsSensitiveOrUrl=$hasRedacted")
        if (file.extension.lowercase() in setOf("srt", "vtt")) {
            val nonBlank = decoded.lineSequence().filter { it.isNotBlank() }.take(5).toList()
            nonBlank.forEach { out("  | ${LogSanitizer.redactUrls(it.take(100))}") }
        }
        return 0
    }

    fun runValidate(dir: File, out: (String) -> Unit = ::println): Int {
        if (!dir.exists() || !dir.isDirectory) {
            out("FAIL validate: dir not found: ${dir.path}")
            return 1
        }
        var checked = 0
        val bangHits = mutableListOf<String>()
        val strRe = Regex("\"(?:\\\\.|[^\"\\\\])*\"")
        val bangRe = Regex("""(?<![=!])!!(?![=])""")
        dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { f ->
                checked++
                f.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && bangRe.containsMatchIn(strRe.replace(trimmed, "\"\""))) {
                        bangHits += "${f.path}:${idx + 1}"
                    }
                }
            }
        out("VALIDATE dir=${dir.path} kotlinFiles=$checked forceUnwraps=${bangHits.size}")
        bangHits.take(20).forEach { out("  !! $it") }
        return if (bangHits.isEmpty()) 0 else 1
    }

    fun runSim(mode: String, out: (String) -> Unit = ::println): Int {
        if (mode == "buffer" || mode == "all") {
            val slow = AdaptiveBufferController.compute(
                AdaptiveBufferController.Inputs(2_400_000L, 2_500_000L, 2.0f, 900L, 0.8f, true, true),
            )
            val fast = AdaptiveBufferController.compute(
                AdaptiveBufferController.Inputs(40_000_000L, 4_000_000L, 1.0f, 250L, 0.35f, true, false),
            )
            out("SIM buffer[slow-2x]: front=${slow.frontBufferSec}s back=${slow.backBufferSec}s resume=${slow.resumeThresholdSec}s (${slow.reason})")
            out("SIM buffer[fast-1x]: front=${fast.frontBufferSec}s back=${fast.backBufferSec}s resume=${fast.resumeThresholdSec}s (${fast.reason})")
        }
        if (mode == "pipeline" || mode == "all") {
            val b1 = PipelineMath.computeBottleneck(25_000L, true, 4_000L, true, 18_000L)
            val b2 = PipelineMath.computeBottleneck(25_000L, true, 22_000L, true, 20_000L)
            out("SIM pipeline[whisper-behind]: bottleneck=$b1 cushion=${PipelineMath.recommendedCushionMs(0.85f)}ms")
            out("SIM pipeline[healthy]: bottleneck=$b2 cushion=${PipelineMath.recommendedCushionMs(0.45f)}ms")
        }
        if (mode == "vad" || mode == "all") {
            val silence = ShortArray(1600)
            val tone = ShortArray(1600) { i -> (sin(i * 0.25) * 10000.0).toInt().toShort() }
            val s = SpeechVadDetector.assessWindow(silence)
            val t = SpeechVadDetector.assessWindow(tone)
            out("SIM vad[silence]: hasSpeech=${s.hasSpeech} ratio=${"%.2f".format(s.speechRatio)}")
            out("SIM vad[speech]:  hasSpeech=${t.hasSpeech} ratio=${"%.2f".format(t.speechRatio)}")
        }
        if (mode == "zero-stall" || mode == "all") {
            val rc = ZeroStallSimSuite.runAll(out)
            if (rc != 0) return rc
        }
        if (mode !in setOf("buffer", "pipeline", "vad", "zero-stall", "all")) {
            out("FAIL sim: unknown mode '$mode' (expected buffer|pipeline|vad|zero-stall|all)")
            return 2
        }
        return 0
    }

    fun runDiffReport(oldFile: File, newFile: File, out: (String) -> Unit = ::println): Int {
        if (!oldFile.isFile || !newFile.isFile) {
            out("FAIL diff-report: file not found (old=${oldFile.isFile} new=${newFile.isFile})")
            return 3
        }
        val oldText = oldFile.readText(StandardCharsets.UTF_8)
        val newText = newFile.readText(StandardCharsets.UTF_8)
        out("DIFF old=${oldFile.name} new=${newFile.name}")
        val diff = DebugReportAnalyzer.diffReports(oldText, newText)
        diff.forEach { out("  $it") }
        return DebugReportAnalyzer.evaluateExitCode(diff)
    }

    fun runValidateReport(reportFile: File, flags: List<String> = emptyList(), out: (String) -> Unit = ::println): Int {
        if (!reportFile.isFile) {
            out("FAIL validate-report: file not found: ${reportFile.path}")
            return 3
        }
        val res = com.substream.browser.data.DebugReportValidator.validate(reportFile.readText(StandardCharsets.UTF_8))
        for (f in res.findings) {
            out("[${f.severity}] ${f.id}: ${f.message}")
            out("        evidence: ${f.evidence}")
        }
        val total = res.errorCount + res.warnCount
        val expectPass = "--expect-pass" in flags
        val expectFailArg = flags.firstOrNull { it == "--expect-fail" || it.startsWith("--expect-fail=") }
        out("VALIDATION SUMMARY: errors=${res.errorCount} warnings=${res.warnCount} total=$total status=${if (res.passed) "PASS" else "FAIL"}")
        if (expectPass) return if (res.passed && total == 0) 0 else 2
        if (expectFailArg != null) {
            val minExpected = expectFailArg.substringAfter('=', "").toIntOrNull() ?: 1
            return if (total >= minExpected) {
                out("EXPECT_FAIL SATISFIED: found=$total >= expected=$minExpected")
                0
            } else {
                out("EXPECT_FAIL VIOLATED: found=$total < expected=$minExpected")
                2
            }
        }
        return if (res.passed) 0 else 2
    }
}

fun main(args: Array<String>) {
    exitProcess(CliRunner.run(args))
}
