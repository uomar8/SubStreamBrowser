package com.substream.browser.ai

import java.util.zip.CRC32

/**
 * Pure-Kotlin GPU OpenCL fallback state machine with:
 * - composite environment fingerprinting (`appVersion | OS/driver | model`)
 * - crash-stage strike counting & exponential TTL recovery (`7d -> 30d -> 90d`)
 * - magic header + CRC32 checksum so truncated/corrupt `gpu_guard.dat` enters CANARY (never blind CLEAN or silent zeros)
 * - backward/forward clock-skew protection so dead-battery/NTP jumps never trap users on CPU
 */
object GpuGuardPolicy {

    enum class State {
        CLEAN,
        PROBATION,
        CPU_FALLBACK,
        CANARY,
    }

    enum class Stage {
        NONE,
        INIT,
        COMPILE,
        DECODE,
    }

    data class GuardRecord(
        val state: State = State.CLEAN,
        val fingerprint: String = "",
        val inFlightStage: Stage = Stage.NONE,
        val initStrikes: Int = 0,
        val decodeStrikes: Int = 0,
        val lastCrashMs: Long = 0L,
        val fallbackTier: Int = 0,
        val retryAfterMs: Long = 0L,
    )

    sealed class DecodeResult {
        data class Ok(val record: GuardRecord) : DecodeResult()
        data class Corrupt(val reason: String) : DecodeResult()
    }

    private const val MAGIC_HEADER = "SSGG1"
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val FIVE_MIN_MS = 5L * 60L * 1000L
    val BACKOFF_TIERS_MS: LongArray = longArrayOf(7L * DAY_MS, 30L * DAY_MS, 90L * DAY_MS)

    private fun sanitizeField(value: String): String =
        value.replace(Regex("[|\\r\\n=\\u0000]"), "_").trim()

    fun buildFingerprint(appVersionCode: Int, osFingerprint: String, modelId: String): String =
        "v$appVersionCode|${sanitizeField(osFingerprint)}|${sanitizeField(modelId)}"

    /** Safe addition that saturates at Long.MAX_VALUE to prevent overflow on far-future clocks. */
    private fun saturatingAdd(a: Long, b: Long): Long =
        if (b > 0L && a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    /** Resets stale fallback state on fingerprint change and guards against clock skew. */
    fun reconcileOnStart(record: GuardRecord, currentFingerprint: String, nowMs: Long): GuardRecord {
        if (record.fingerprint.isNotEmpty() && record.fingerprint != currentFingerprint) {
            return GuardRecord(
                state = State.CLEAN,
                fingerprint = currentFingerprint,
            )
        }
        var base = if (record.fingerprint.isEmpty()) record.copy(fingerprint = currentFingerprint) else record
        // Clock skew guard: if wall clock jumped backwards > 5 minutes since last crash, re-anchor retry wait.
        if (base.state == State.CPU_FALLBACK && base.lastCrashMs > 0L && nowMs < base.lastCrashMs - FIVE_MIN_MS) {
            val activeTierIdx = (base.fallbackTier - 1).coerceIn(0, BACKOFF_TIERS_MS.lastIndex)
            val reAnchoredRetry = saturatingAdd(nowMs, BACKOFF_TIERS_MS[activeTierIdx])
            base = base.copy(lastCrashMs = nowMs, retryAfterMs = reAnchoredRetry)
        }
        val afterCrash = if (base.inFlightStage != Stage.NONE) {
            recordStrike(base.copy(inFlightStage = Stage.NONE), base.inFlightStage, nowMs)
        } else {
            base
        }
        return if (afterCrash.state == State.CPU_FALLBACK && nowMs >= afterCrash.retryAfterMs && afterCrash.retryAfterMs > 0L) {
            afterCrash.copy(state = State.CANARY)
        } else {
            afterCrash
        }
    }

    fun recordStrike(record: GuardRecord, stage: Stage, nowMs: Long): GuardRecord {
        val within24h = record.lastCrashMs > 0L && nowMs >= record.lastCrashMs && (nowMs - record.lastCrashMs) <= DAY_MS
        val newInit = if (stage == Stage.INIT || stage == Stage.COMPILE) {
            record.initStrikes.coerceAtLeast(0) + 1
        } else {
            record.initStrikes.coerceAtLeast(0)
        }
        val newDecode = when {
            stage == Stage.DECODE && within24h -> record.decodeStrikes.coerceAtLeast(0) + 1
            stage == Stage.DECODE -> 1
            else -> record.decodeStrikes.coerceAtLeast(0)
        }
        val tripFallback = newInit >= 2 || newDecode >= 3 || record.state == State.CANARY
        return if (tripFallback) {
            val tierIdx = record.fallbackTier.coerceIn(0, BACKOFF_TIERS_MS.lastIndex)
            val nextTier = (tierIdx + 1).coerceAtMost(BACKOFF_TIERS_MS.lastIndex)
            record.copy(
                state = State.CPU_FALLBACK,
                inFlightStage = Stage.NONE,
                initStrikes = newInit,
                decodeStrikes = newDecode,
                lastCrashMs = nowMs,
                fallbackTier = nextTier,
                retryAfterMs = saturatingAdd(nowMs, BACKOFF_TIERS_MS[tierIdx]),
            )
        } else {
            record.copy(
                state = State.PROBATION,
                inFlightStage = Stage.NONE,
                initStrikes = newInit,
                decodeStrikes = newDecode,
                lastCrashMs = nowMs,
            )
        }
    }

    fun markSuccess(record: GuardRecord, currentFingerprint: String): GuardRecord = GuardRecord(
        state = State.CLEAN,
        fingerprint = currentFingerprint,
    )

    fun shouldAllowGpu(record: GuardRecord): Boolean =
        record.state == State.CLEAN || record.state == State.PROBATION || record.state == State.CANARY

    private fun crc32Hex(payload: String): String {
        val crc = CRC32()
        crc.update(payload.toByteArray(Charsets.UTF_8))
        return "%08x".format(crc.value)
    }

    fun serialize(record: GuardRecord): String {
        val safeFp = record.fingerprint.replace(Regex("[\\r\\n=\\u0000]"), "_").trim()
        val body = buildString {
            append("state=").append(record.state.name).append('\n')
            append("fp=").append(safeFp).append('\n')
            append("inFlight=").append(record.inFlightStage.name).append('\n')
            append("initStrikes=").append(record.initStrikes.coerceAtLeast(0)).append('\n')
            append("decodeStrikes=").append(record.decodeStrikes.coerceAtLeast(0)).append('\n')
            append("lastCrashMs=").append(record.lastCrashMs).append('\n')
            append("tier=").append(record.fallbackTier.coerceIn(0, BACKOFF_TIERS_MS.lastIndex)).append('\n')
            append("retryAfterMs=").append(record.retryAfterMs).append('\n')
        }
        return "$MAGIC_HEADER:${crc32Hex(body)}\n$body"
    }

    fun decode(raw: String): DecodeResult {
        val nl = raw.indexOf('\n')
        if (nl <= 0) return DecodeResult.Corrupt("missing header")
        val header = raw.substring(0, nl)
        val expectedPrefix = "$MAGIC_HEADER:"
        if (!header.startsWith(expectedPrefix)) return DecodeResult.Corrupt("bad magic")
        val expectedCrc = header.removePrefix(expectedPrefix)
        val body = raw.substring(nl + 1)
        if (expectedCrc != crc32Hex(body)) return DecodeResult.Corrupt("crc mismatch")

        val map = LinkedHashMap<String, String>()
        for (line in body.lineSequence()) {
            if (line.isBlank()) continue
            val idx = line.indexOf('=')
            if (idx <= 0) return DecodeResult.Corrupt("malformed line")
            map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
        val state = runCatching { State.valueOf(map["state"] ?: return DecodeResult.Corrupt("missing state")) }
            .getOrElse { return DecodeResult.Corrupt("bad state") }
        val stage = runCatching { Stage.valueOf(map["inFlight"] ?: return DecodeResult.Corrupt("missing stage")) }
            .getOrElse { return DecodeResult.Corrupt("bad stage") }
        val initStrikes = map["initStrikes"]?.toIntOrNull() ?: return DecodeResult.Corrupt("bad initStrikes")
        val decodeStrikes = map["decodeStrikes"]?.toIntOrNull() ?: return DecodeResult.Corrupt("bad decodeStrikes")
        val lastCrashMs = map["lastCrashMs"]?.toLongOrNull() ?: return DecodeResult.Corrupt("bad lastCrashMs")
        val tier = map["tier"]?.toIntOrNull() ?: return DecodeResult.Corrupt("bad tier")
        val retryAfterMs = map["retryAfterMs"]?.toLongOrNull() ?: return DecodeResult.Corrupt("bad retryAfterMs")
        return DecodeResult.Ok(
            GuardRecord(
                state = state,
                fingerprint = map["fp"].orEmpty(),
                inFlightStage = stage,
                initStrikes = initStrikes,
                decodeStrikes = decodeStrikes,
                lastCrashMs = lastCrashMs,
                fallbackTier = tier,
                retryAfterMs = retryAfterMs,
            ),
        )
    }

    /** Parses [raw], returning CANARY on corrupt/truncated payloads (never silent blind CLEAN). */
    fun parse(raw: String): GuardRecord = when (val res = decode(raw)) {
        is DecodeResult.Ok -> res.record
        is DecodeResult.Corrupt -> GuardRecord(state = State.CANARY)
    }

    fun describe(record: GuardRecord, nowMs: Long): String {
        val ttlDays = if (record.retryAfterMs > nowMs) ((record.retryAfterMs - nowMs) / DAY_MS).coerceAtLeast(0L) else 0L
        return when (record.state) {
            State.CLEAN -> "CLEAN"
            State.PROBATION -> "PROBATION(init=${record.initStrikes},dec=${record.decodeStrikes})"
            State.CANARY -> "CANARY(tier=${record.fallbackTier})"
            State.CPU_FALLBACK -> "CPU_FALLBACK(init=${record.initStrikes},dec=${record.decodeStrikes},ttl=${ttlDays}d)"
        }
    }
}
