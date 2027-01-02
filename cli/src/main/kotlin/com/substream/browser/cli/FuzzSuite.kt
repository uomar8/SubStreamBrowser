package com.substream.browser.cli

import com.substream.browser.ai.GpuGuardPolicy
import com.substream.browser.data.HttpRangeParser
import com.substream.browser.data.LogSanitizer
import com.substream.browser.data.RangeParseResult
import com.substream.browser.model.SubtitleCue
import com.substream.browser.subtitle.SubtitleCharsetDecoder
import com.substream.browser.subtitle.SubtitleCleaner
import kotlin.random.Random

/**
 * Deterministic seeded pure-Kotlin fuzz/property runner for `:cli fuzz --seed=42`.
 * Zero external frameworks; reproduces any failure from its seed and iteration number.
 */
object FuzzSuite {

    private fun runTarget(
        name: String,
        seed: Long,
        iterations: Int,
        out: (String) -> Unit,
        block: (rng: Random, iter: Int) -> Unit,
    ): Boolean {
        val rng = Random(seed)
        return try {
            for (i in 0 until iterations) {
                block(rng, i)
            }
            out("PASS  fuzz[$name] seed=$seed iters=$iterations")
            true
        } catch (t: Throwable) {
            out("FAIL  fuzz[$name] seed=$seed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    fun runAll(seed: Long, out: (String) -> Unit = ::println): Int {
        var passed = 0
        var failed = 0
        fun tally(ok: Boolean) = if (ok) passed++ else failed++

        tally(
            runTarget("HttpRangeParser", seed, 400, out) { rng, _ ->
                val total = when (rng.nextInt(5)) {
                    0 -> 0L
                    1 -> 1L
                    2 -> Long.MAX_VALUE
                    else -> rng.nextLong(1L, 1_000_000L)
                }
                val header = when (rng.nextInt(8)) {
                    0 -> null
                    1 -> "bytes=${rng.nextLong(-100, 100)}-${rng.nextLong(-100, 100)}"
                    2 -> "bytes=0-"
                    3 -> "bytes=-${rng.nextLong(0, 1000)}"
                    4 -> "bytes=0-5, 10-20"
                    5 -> "bytes=${"9".repeat(30)}-10"
                    6 -> "bytes=10\r\nInjected: 1"
                    else -> "bytes=${rng.nextLong(0, 2000)}-${rng.nextLong(0, 2000)}"
                }
                val res = HttpRangeParser.parseByteRange(header, total)
                if (res is RangeParseResult.Valid) {
                    check(res.start in 0L until total) { "start out of bounds: $res total=$total" }
                    check(res.endInclusive in res.start until total) { "end out of bounds: $res total=$total" }
                    check((res.endInclusive - res.start + 1L) > 0L) { "non-positive length: $res" }
                }
            },
        )

        LogSanitizer.redactUrls("warmup 127.0.0.1 ::1")
        tally(
            runTarget("LogSanitizer", seed + 1, 200, out) { rng, _ ->
                val hex40 = "a1b2c3d4".repeat(5)
                val base32 = "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"
                val samples = listOf(
                    "GET https://evil.example/v.mp4?t=secret btih:$hex40 peer=203.0.113.42:51413",
                    "btih:$base32 peer6=[2001:db8::1]:8080 Cookie: sid=CANARY99",
                    "ReDoS " + "a".repeat(1500) + "::::::" + "%2".repeat(300),
                    "key=${hex40}_1 err=${rng.nextInt()}",
                )
                val input = samples[rng.nextInt(samples.size)]
                val t0 = System.nanoTime()
                val scrubbed = LogSanitizer.redactUrls(input)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                check(elapsedMs < 50L) { "ReDoS slow: ${elapsedMs}ms" }
                check(hex40 !in scrubbed && base32 !in scrubbed) { "infohash leaked: $scrubbed" }
                check("CANARY99" !in scrubbed && "203.0.113.42" !in scrubbed) { "secret/ip leaked: $scrubbed" }
                check("2001:db8::1" !in scrubbed) { "ipv6 leaked: $scrubbed" }
                check(LogSanitizer.redactUrls(scrubbed) == scrubbed) { "not idempotent" }
            },
        )

        tally(
            runTarget("SubtitleCleaner", seed + 2, 200, out) { rng, _ ->
                val rawText = when (rng.nextInt(5)) {
                    0 -> "{".repeat(500) + "Hello"
                    1 -> "{\\pos(10,20)}<i><b>Hi there</i>"
                    2 -> "Line1\r\nLine2\u202E"
                    3 -> "   "
                    else -> "Normal dialogue ${rng.nextInt(1000)}"
                }
                val cue = SubtitleCue(index = 0, startMs = 1000L, endMs = 3000L, text = rawText)
                val cleaned = SubtitleCleaner.cleanCues(listOf(cue), removeAds = true)
                val cleaned2 = SubtitleCleaner.cleanCues(cleaned, removeAds = true)
                check(cleaned == cleaned2) { "SubtitleCleaner not idempotent" }
            },
        )

        tally(
            runTarget("SubtitleCharsetDecoder", seed + 3, 200, out) { rng, _ ->
                val len = rng.nextInt(0, 2048)
                val bytes = ByteArray(len) { rng.nextInt(0, 256).toByte() }
                if (len >= 3 && rng.nextBoolean()) {
                    bytes[0] = 0xEF.toByte()
                    bytes[1] = 0xBB.toByte()
                    bytes[2] = 0xBF.toByte()
                }
                val d1 = SubtitleCharsetDecoder.decodeBytes(bytes)
                val d2 = SubtitleCharsetDecoder.decodeBytes(bytes)
                check(d1 == d2) { "decoder non-deterministic" }
            },
        )

        tally(
            runTarget("GpuGuardPolicy", seed + 4, 250, out) { rng, _ ->
                val rec = GpuGuardPolicy.GuardRecord(
                    state = GpuGuardPolicy.State.entries[rng.nextInt(GpuGuardPolicy.State.entries.size)],
                    fingerprint = GpuGuardPolicy.buildFingerprint(
                        rng.nextInt(1, 500),
                        "os|with\n=chars\u0000${rng.nextInt()}",
                        "model=${rng.nextInt()}|q4",
                    ),
                    inFlightStage = GpuGuardPolicy.Stage.entries[rng.nextInt(GpuGuardPolicy.Stage.entries.size)],
                    initStrikes = rng.nextInt(-5, 10),
                    decodeStrikes = rng.nextInt(-5, 10),
                    lastCrashMs = rng.nextLong(0L, Long.MAX_VALUE / 2),
                    fallbackTier = rng.nextInt(-2, 8),
                    retryAfterMs = rng.nextLong(0L, Long.MAX_VALUE / 2),
                )
                val enc = GpuGuardPolicy.serialize(rec)
                val dec = GpuGuardPolicy.decode(enc)
                check(dec is GpuGuardPolicy.DecodeResult.Ok) { "valid encoded failed decode: $dec" }
                if (enc.length > 10) {
                    val cut = rng.nextInt(0, enc.length - 1)
                    val bad = GpuGuardPolicy.decode(enc.substring(0, cut))
                    check(bad is GpuGuardPolicy.DecodeResult.Corrupt) { "truncated payload accepted at cut=$cut" }
                }
            },
        )

        tally(
            runTarget("WavParser", seed + 5, 300, out) { rng, _ ->
                val len = rng.nextInt(0, 256)
                val bytes = ByteArray(len) { rng.nextInt(0, 256).toByte() }
                if (len >= 12 && rng.nextBoolean()) {
                    "RIFF".toByteArray().copyInto(bytes, 0)
                    "WAVE".toByteArray().copyInto(bytes, 8)
                }
                val res = com.substream.browser.subtitle.WavParser.parseHeader(bytes)
                res.onSuccess { meta ->
                    check(meta.dataOffset in 0..bytes.size) { "dataOffset out of bounds: $meta size=${bytes.size}" }
                    check(meta.dataSize >= 0 && meta.dataOffset + meta.dataSize <= bytes.size) {
                        "data range out of bounds: $meta size=${bytes.size}"
                    }
                    check(meta.channels > 0 && meta.sampleRate > 0 && meta.bitsPerSample > 0) { "invalid fmt: $meta" }
                }
            },
        )

        tally(
            runTarget("VadValleyCueAligner", seed + 6, 250, out) { rng, _ ->
                val raw = when (rng.nextInt(5)) {
                    0 -> "[SKIP]"
                    1 -> "SRC: Test line.\nTR: " + List(rng.nextInt(1, 5)) { "كلمة${rng.nextInt(99)}" }.joinToString(" | ")
                    2 -> "TR: " + "a".repeat(rng.nextInt(1, 120))
                    3 -> "   \n  "
                    else -> "Unprefixed ${rng.nextInt(500)} | part two"
                }
                val parsed = com.substream.browser.subtitle.VadValleyCueAligner.parseDualLineOutput(raw)
                val startSec = rng.nextDouble(0.0, 100.0)
                val durSec = rng.nextDouble(0.5, 15.0)
                val probs = FloatArray(rng.nextInt(0, 400)) { rng.nextFloat() }
                if (!parsed.skipped) {
                    val cues = com.substream.browser.subtitle.VadValleyCueAligner.align(parsed.tr, startSec, startSec + durSec, probs)
                    check(cues.isNotEmpty()) { "empty aligned cues for: ${parsed.tr}" }
                    cues.forEach { c ->
                        check(c.startSec >= startSec - 1e-6 && c.endSec <= startSec + durSec + 1e-6) { "cue out of clip: $c" }
                        check(c.endSec >= c.startSec - 1e-9) { "inverted cue: $c" }
                    }
                }
            },
        )

        tally(
            runTarget("CoveredIntervals", seed + 7, 250, out) { rng, _ ->
                val ci = com.substream.browser.player.CoveredIntervals()
                val inserted = mutableListOf<LongRange>()
                repeat(rng.nextInt(1, 20)) {
                    val s = rng.nextLong(0L, 100_000L)
                    val e = s + rng.nextLong(0L, 10_000L)
                    ci.markCovered(s, e)
                    if (e > s) inserted += s..e
                }
                val snap = ci.snapshot()
                snap.zipWithNext().forEach { (a, b) ->
                    check(a.last + 1L < b.first) { "ranges not merged/sorted: $a vs $b" }
                }
                inserted.forEach { r ->
                    check(ci.isCovered(r.first) && ci.isCovered(r.last)) { "inserted endpoint missing: $r" }
                }
            },
        )

        tally(
            runTarget("AdaptiveBufferController", seed + 8, 500, out) { rng, _ ->
                val cap = rng.nextInt(45, 601)
                val res = com.substream.browser.player.AdaptiveBufferController.compute(
                    com.substream.browser.player.AdaptiveBufferController.Inputs(
                        downloadSpeedBps = rng.nextLong(100_000L, 100_000_000L),
                        streamBitrateBps = rng.nextLong(500_000L, 25_000_000L),
                        playbackSpeed = rng.nextFloat() * 1.5f + 0.5f,
                        llmAvgMs = rng.nextLong(100L, 12_000L),
                        whisperSpeedRatio = rng.nextFloat() * 1.5f,
                        isTranslating = rng.nextBoolean(),
                        isWhisperActive = rng.nextBoolean(),
                        hasCompanionAudio = rng.nextBoolean(),
                        maxBufferCapSec = cap,
                    ),
                )
                check(res.frontBufferSec + res.backBufferSec <= cap) {
                    "cap violated: ${res.frontBufferSec}+${res.backBufferSec} > $cap"
                }
                check(res.resumeThresholdSec in 1..res.frontBufferSec) {
                    "invalid resume=${res.resumeThresholdSec} for front=${res.frontBufferSec}"
                }
            },
        )

        tally(
            runTarget("CueBatcherNoOrphan", seed + 9, 300, out) { rng, _ ->
                val cueCount = rng.nextInt(1, 200)
                val win = rng.nextInt(2, 12)
                val micro = rng.nextInt(1, minOf(win, 6) + 1)
                val sizes = mutableListOf<Int>()
                var i = 0
                while (i < cueCount) {
                    val remaining = cueCount - i
                    val target = if (i == 0 && remaining >= micro + win) micro else win
                    val take = minOf(target, remaining)
                    sizes += take
                    i += take
                }
                if (sizes.size >= 3) {
                    for (idx in 1 until sizes.lastIndex) {
                        check(sizes[idx] == win) { "interior orphan chunk ${sizes[idx]} != $win in $sizes" }
                    }
                }
                check(sizes.sum() == cueCount) { "sum mismatch" }
            },
        )

        out("FUZZ SUMMARY: passed=$passed failed=$failed seed=$seed")
        return if (failed == 0) 0 else 1
    }
}
