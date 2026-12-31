package com.substream.browser.player

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

/**
 * Manages [LoudnessEnhancer] (100%..200% boost -> 0..1500 mB) and [Equalizer] presets
 * bound to ExoPlayer's current audio session ID.
 */
@OptIn(UnstableApi::class)
internal class PlayerAudioEffects {
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessEnhancerSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var equalizer: Equalizer? = null
    private var equalizerSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    fun applyAudioBoost(sessionId: Int, percent: Int) {
        runCatching {
            if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
            if (loudnessEnhancer != null && loudnessEnhancerSessionId != sessionId) {
                runCatching { loudnessEnhancer?.release() }
                loudnessEnhancer = null
                loudnessEnhancerSessionId = C.AUDIO_SESSION_ID_UNSET
            }
            if (percent <= 100) {
                loudnessEnhancer?.enabled = false
                return
            }
            val enhancer = loudnessEnhancer ?: LoudnessEnhancer(sessionId).also {
                loudnessEnhancer = it
                loudnessEnhancerSessionId = sessionId
            }
            val gainMb = ((percent - 100) * 15).coerceIn(0, 1500)
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = true
        }
    }

    fun applyEqPreset(sessionId: Int, preset: EqPreset) {
        runCatching {
            if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
            if (equalizer != null && equalizerSessionId != sessionId) {
                runCatching { equalizer?.release() }
                equalizer = null
                equalizerSessionId = C.AUDIO_SESSION_ID_UNSET
            }
            if (preset == EqPreset.FLAT) {
                equalizer?.enabled = false
                return
            }
            val eq = equalizer ?: Equalizer(0, sessionId).also {
                equalizer = it
                equalizerSessionId = sessionId
            }
            val bands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minLv = range[0].toInt()
            val maxLv = range[1].toInt()
            for (b in 0 until bands) {
                val freqHz = eq.getCenterFreq(b.toShort()) / 1000
                val target = when (preset) {
                    EqPreset.FLAT -> 0
                    EqPreset.VOICE -> when { freqHz < 200 -> (minLv * 0.25f).toInt(); freqHz in 800..3600 -> (maxLv * 0.65f).toInt(); else -> (maxLv * 0.15f).toInt() }
                    EqPreset.BASS -> when { freqHz <= 180 -> (maxLv * 0.75f).toInt(); freqHz <= 400 -> (maxLv * 0.35f).toInt(); else -> 0 }
                    EqPreset.NIGHT -> when { freqHz <= 180 -> (minLv * 0.35f).toInt(); freqHz in 800..3200 -> (maxLv * 0.35f).toInt(); else -> (minLv * 0.15f).toInt() }
                }.coerceIn(minLv, maxLv).toShort()
                eq.setBandLevel(b.toShort(), target)
            }
            eq.enabled = true
        }
    }

    fun release() {
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        loudnessEnhancerSessionId = C.AUDIO_SESSION_ID_UNSET
        runCatching { equalizer?.release() }
        equalizer = null
        equalizerSessionId = C.AUDIO_SESSION_ID_UNSET
    }
}
