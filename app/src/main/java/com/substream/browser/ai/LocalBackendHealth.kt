package com.substream.browser.ai

import android.content.Context
import android.os.Build
import com.substream.browser.BuildConfig
import java.io.File
import java.io.FileOutputStream

/**
 * Crash-safe GPU OpenCL guard backed by atomic `gpu_guard.dat` (temp -> fsync -> rename)
 * instead of async SharedPreferences, so markers survive SIGSEGV/SIGABRT.
 * Uses [GpuGuardPolicy] for composite envFingerprint auto-reset and TTL recovery.
 */
class LocalBackendHealth(context: Context) {
    private val appContext = context.applicationContext
    private val guardDir = File(appContext.noBackupFilesDir ?: appContext.filesDir, "gpu_guard")
    private val guardFile = File(guardDir, "gpu_guard.dat")
    private val lock = Any()

    private fun currentFingerprint(modelPath: String): String {
        val modelId = File(modelPath).name.ifBlank { "default" }
        return GpuGuardPolicy.buildFingerprint(BuildConfig.VERSION_CODE, Build.FINGERPRINT.orEmpty(), modelId)
    }

    private fun readRecordLocked(): GpuGuardPolicy.GuardRecord {
        if (!guardFile.isFile) return GpuGuardPolicy.GuardRecord()
        return runCatching { GpuGuardPolicy.parse(guardFile.readText(Charsets.UTF_8)) }
            .getOrDefault(GpuGuardPolicy.GuardRecord())
    }

    private fun writeRecordAtomicLocked(record: GpuGuardPolicy.GuardRecord): Boolean = runCatching {
        if (!guardDir.exists()) guardDir.mkdirs()
        val tmp = File(guardDir, "gpu_guard.dat.tmp")
        val bytes = GpuGuardPolicy.serialize(record).toByteArray(Charsets.UTF_8)
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        if (!tmp.renameTo(guardFile)) {
            guardFile.writeBytes(bytes)
            tmp.delete()
        }
        true
    }.onFailure { e ->
        com.substream.browser.model.AiTrace.log("LLM_GUARD_ERR", "persist failed: ${e.javaClass.simpleName}")
    }.getOrDefault(false)

    fun recoverIncompleteGpuInit(modelPath: String = ""): String? = synchronized(lock) {
        val raw = readRecordLocked()
        val fp = if (modelPath.isNotBlank()) currentFingerprint(modelPath) else raw.fingerprint
        val reconciled = GpuGuardPolicy.reconcileOnStart(raw, fp, System.currentTimeMillis())
        if (reconciled != raw) {
            writeRecordAtomicLocked(reconciled)
            com.substream.browser.model.AiTrace.recordEvent("LM", "GPU_GUARD", kv = "${raw.state.name}->${reconciled.state.name},init=${reconciled.initStrikes},dec=${reconciled.decodeStrikes}")
        }
        if (raw.inFlightStage != GpuGuardPolicy.Stage.NONE) raw.fingerprint.ifBlank { "gpu" } else null
    }

    fun shouldForceCpu(modelPath: String): Boolean = synchronized(lock) {
        val fp = currentFingerprint(modelPath)
        val raw = readRecordLocked()
        val reconciled = GpuGuardPolicy.reconcileOnStart(raw, fp, System.currentTimeMillis())
        if (reconciled != raw) {
            writeRecordAtomicLocked(reconciled)
            com.substream.browser.model.AiTrace.recordEvent("LM", "GPU_GUARD", kv = "${raw.state.name}->${reconciled.state.name},fp_match=${raw.fingerprint == fp}")
        }
        !GpuGuardPolicy.shouldAllowGpu(reconciled)
    }

    fun hasAnyCpuSafeMode(): Boolean = synchronized(lock) {
        val raw = readRecordLocked()
        raw.state == GpuGuardPolicy.State.CPU_FALLBACK
    }

    /** Human-readable GPU guard state & provenance for debug reports, or null when CLEAN. */
    fun describeCpuSafeMode(): String? = synchronized(lock) {
        val raw = readRecordLocked()
        if (raw.state == GpuGuardPolicy.State.CLEAN && raw.inFlightStage == GpuGuardPolicy.Stage.NONE) return null
        val desc = GpuGuardPolicy.describe(raw, System.currentTimeMillis())
        val ver = raw.fingerprint.substringBefore('|', "")
        return if (ver.isNotBlank()) "$desc[$ver]" else desc
    }

    /** Writes IN_FLIGHT marker before native OpenCL init; returns false if storage cannot persist it safely. */
    fun markGpuInitStarted(modelPath: String): Boolean = synchronized(lock) {
        val fp = currentFingerprint(modelPath)
        val base = GpuGuardPolicy.reconcileOnStart(readRecordLocked(), fp, System.currentTimeMillis())
        writeRecordAtomicLocked(base.copy(fingerprint = fp, inFlightStage = GpuGuardPolicy.Stage.INIT))
    }

    fun markGpuInitSucceeded(modelPath: String) = synchronized(lock) {
        val fp = currentFingerprint(modelPath)
        writeRecordAtomicLocked(GpuGuardPolicy.markSuccess(readRecordLocked(), fp))
    }

    fun markGpuInitFailed() = synchronized(lock) {
        val raw = readRecordLocked()
        val stage = if (raw.inFlightStage != GpuGuardPolicy.Stage.NONE) raw.inFlightStage else GpuGuardPolicy.Stage.INIT
        writeRecordAtomicLocked(GpuGuardPolicy.recordStrike(raw, stage, System.currentTimeMillis()))
    }

    /** Clears an in-flight INIT marker without recording a strike (for cancellation or missing-file IOException). */
    fun clearInFlightMarker() = synchronized(lock) {
        val raw = readRecordLocked()
        if (raw.inFlightStage != GpuGuardPolicy.Stage.NONE) {
            writeRecordAtomicLocked(raw.copy(inFlightStage = GpuGuardPolicy.Stage.NONE))
        }
    }

    fun clearCpuSafeMode() = synchronized(lock) {
        runCatching {
            if (guardFile.exists()) guardFile.delete()
            File(guardDir, "gpu_guard.dat.tmp").delete()
        }
        // Also clear legacy SharedPreferences keys from older versions.
        appContext.getSharedPreferences("substream_gpu_health", Context.MODE_PRIVATE)
            .edit().clear().apply()
    }
}
