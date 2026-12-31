package com.substream.browser.ai

import android.content.Context

/**
 * AI-NOTE: Crash-safe GPU initialization guard (inspired by PokeClaw's LocalBackendHealth).
 * Records a pending marker right before native GPU OpenCL `Engine.initialize()`. If the native
 * driver segfaults/kills the process mid-init, the next launch sees the un-cleared marker and
 * automatically forces CPU-safe mode for that model so the app never crash-loops.
 */
class LocalBackendHealth(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("substream_gpu_health", Context.MODE_PRIVATE)

    fun recoverIncompleteGpuInit(): String? {
        val pending = prefs.getString("pending_gpu_model", null) ?: return null
        val updated = (prefs.getStringSet("cpu_safe_models", emptySet()) ?: emptySet()) + pending
        prefs.edit()
            .remove("pending_gpu_model")
            .putStringSet("cpu_safe_models", updated)
            .apply()
        return pending
    }

    fun shouldForceCpu(modelPath: String): Boolean {
        recoverIncompleteGpuInit()
        return modelPath in (prefs.getStringSet("cpu_safe_models", emptySet()) ?: emptySet())
    }

    fun hasAnyCpuSafeMode(): Boolean {
        recoverIncompleteGpuInit()
        return !(prefs.getStringSet("cpu_safe_models", emptySet()).isNullOrEmpty())
    }

    fun markGpuInitStarted(modelPath: String) {
        prefs.edit().putString("pending_gpu_model", modelPath).commit()
    }

    fun markGpuInitSucceeded(modelPath: String) {
        val editor = prefs.edit().remove("pending_gpu_model")
        val existing = prefs.getStringSet("cpu_safe_models", emptySet()) ?: emptySet()
        if (modelPath in existing) {
            editor.putStringSet("cpu_safe_models", existing - modelPath)
        }
        editor.apply()
    }

    fun markGpuInitFailed() {
        prefs.edit().remove("pending_gpu_model").apply()
    }

    fun clearCpuSafeMode() {
        prefs.edit().remove("pending_gpu_model").remove("cpu_safe_models").apply()
    }
}
