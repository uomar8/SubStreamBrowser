package com.substream.browser.subtitle

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Free, On-Device Voice-to-Subtitle (ASR) engine using Android's built-in SpeechRecognizer
 * (prefers Android 12+ on-device offline recognizer when available, zero API keys, 0 MB APK bloat).
 *
 * Continuously transcribes spoken video audio into live timestamped cues that pipe straight into
 * our subtitle overlay and Online/Offline AI translator.
 */
class LiveVoiceSubtitleEngine(
    private val context: Context,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onStatusChanged: (String) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var isListening = false
    private var languageTag: String = Locale.US.toLanguageTag()
    private var consecutiveErrors = 0

    private fun createRecognizer(): SpeechRecognizer? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> {
            onStatusChanged("Listening (On-Device Offline AI ASR)...")
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        }
        SpeechRecognizer.isRecognitionAvailable(context) -> {
            onStatusChanged("Listening (Android Speech AI)...")
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        else -> null
    }

    fun start(langTag: String = "en-US") {
        languageTag = langTag
        if (isListening) return
        isListening = true
        consecutiveErrors = 0
        mainHandler.post {
            runCatching {
                val rec = createRecognizer() ?: run {
                    isListening = false
                    onStatusChanged("Speech recognition unavailable on this device")
                    return@post
                }
                rec.setRecognitionListener(listener)
                recognizer = rec
                beginListeningCycle()
            }.onFailure { err ->
                isListening = false
                onStatusChanged("ASR error: ${err.message}")
            }
        }
    }

    fun stop() {
        isListening = false
        mainHandler.post {
            runCatching {
                recognizer?.stopListening()
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
            onStatusChanged("Voice-to-Subtitle stopped")
        }
    }

    private fun beginListeningCycle() {
        if (!isListening) return
        val rec = recognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { rec.startListening(intent) }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!isListening) return
        mainHandler.postDelayed({ beginListeningCycle() }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            if (!isListening) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    stop()
                    onStatusChanged("Mic permission required for ASR")
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> {
                    stop()
                    onStatusChanged("Speech language not supported ($languageTag)")
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    consecutiveErrors++
                    runCatching { recognizer?.cancel(); recognizer?.destroy() }
                    recognizer = createRecognizer()?.also { it.setRecognitionListener(this) }
                    if (consecutiveErrors <= 3) beginListeningCycle()
                    else scheduleRestart((200L shl consecutiveErrors.coerceAtMost(4)).coerceAtMost(3200L))
                }
                else -> {
                    consecutiveErrors++
                    val backoff = (200L shl consecutiveErrors.coerceAtMost(4)).coerceAtMost(3200L)
                    scheduleRestart(backoff)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            consecutiveErrors = 0
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim()
            if (!text.isNullOrBlank()) {
                onFinalText(text)
            }
            beginListeningCycle()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            consecutiveErrors = 0
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim()
            if (!text.isNullOrBlank()) {
                onPartialText(text)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
