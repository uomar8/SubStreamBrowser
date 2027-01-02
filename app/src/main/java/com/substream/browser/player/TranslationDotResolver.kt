package com.substream.browser.player

import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.AiRunState

enum class TranslationDotStatus {
    READY,
    BUSY,
    IDLE,
    UNAVAILABLE,
}

/**
 * Pure resolver for the Translate button status dot across ALL translation engines
 * (Google Online, Offline ML Kit, Local LLM, and Auto Fallback).
 */
object TranslationDotResolver {
    fun resolve(
        engineMode: TranslationEngineMode,
        liveLlmState: AiRunState,
        isNetworkOnline: Boolean,
        isGoogleCoolingDown: Boolean,
    ): TranslationDotStatus = when (engineMode) {
        TranslationEngineMode.ONLINE_GOOGLE -> when {
            !isNetworkOnline -> TranslationDotStatus.UNAVAILABLE
            isGoogleCoolingDown -> TranslationDotStatus.BUSY
            else -> TranslationDotStatus.READY
        }
        TranslationEngineMode.OFFLINE_MLKIT -> TranslationDotStatus.READY
        TranslationEngineMode.LOCAL_LLM_LITERT -> when (liveLlmState) {
            AiRunState.ON_HOLD, AiRunState.ACTIVE -> TranslationDotStatus.READY
            AiRunState.LOADING -> TranslationDotStatus.BUSY
            AiRunState.IDLE -> TranslationDotStatus.IDLE
            AiRunState.ERROR -> TranslationDotStatus.UNAVAILABLE
        }
        TranslationEngineMode.AUTO_FALLBACK -> when {
            liveLlmState == AiRunState.ON_HOLD || liveLlmState == AiRunState.ACTIVE -> TranslationDotStatus.READY
            liveLlmState == AiRunState.LOADING -> TranslationDotStatus.BUSY
            else -> TranslationDotStatus.READY
        }
    }
}
