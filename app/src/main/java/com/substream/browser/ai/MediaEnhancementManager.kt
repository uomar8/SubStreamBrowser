package com.substream.browser.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.google.android.gms.common.api.Status
import com.google.android.gms.media.effect.enhancement.Enhancement
import com.google.android.gms.media.effect.enhancement.EnhancementCallback
import com.google.android.gms.media.effect.enhancement.EnhancementClient
import com.google.android.gms.media.effect.enhancement.EnhancementMode
import com.google.android.gms.media.effect.enhancement.EnhancementOptions
import com.google.android.gms.media.effect.enhancement.EnhancementSession
import com.google.android.gms.media.effect.enhancement.EnhancementSessionCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class MediaEnhancementStatus(val label: String) {
    IDLE("IDLE"),
    DISABLED_BY_AI_TOGGLE("OFF (AI master switch)"),
    UNSUPPORTED("UNSUPPORTED"),
    MODULE_NOT_INSTALLED("MODULE_MISSING"),
    READY("READY"),
    ERROR("ERROR"),
}

/**
 * Lazy wrapper around Google Play services Media Enhancement API (on-device GPU/NPU
 * tonemapping, deblurring/denoising, and upscaling).
 *
 * Strictly gated by the global AI master switch ([setAiFeaturesEnabled]). Turning AI OFF
 * immediately fences in-flight calls and releases the heavyweight [EnhancementSession]
 * under [sessionMutex] so release never races with active processing.
 */
class MediaEnhancementManager(context: Context) {
    private val appContext = context.applicationContext
    private val sessionGen = com.substream.browser.model.SessionGeneration()
    private val sessionMutex = Mutex()
    private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbackExecutor = Dispatchers.IO.asExecutor()

    private val _status = MutableStateFlow(MediaEnhancementStatus.IDLE)
    val status: StateFlow<MediaEnhancementStatus> = _status.asStateFlow()

    @Volatile private var aiFeaturesEnabled: Boolean = true
    @Volatile private var client: EnhancementClient? = null
    private var session: EnhancementSession? = null
    private var sessionWidth: Int = 0
    private var sessionHeight: Int = 0

    fun setAiFeaturesEnabled(enabled: Boolean) {
        if (aiFeaturesEnabled == enabled) return
        aiFeaturesEnabled = enabled
        if (!enabled) {
            sessionGen.next()
            _status.value = MediaEnhancementStatus.DISABLED_BY_AI_TOGGLE
            com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = MediaEnhancementStatus.DISABLED_BY_AI_TOGGLE.label
            com.substream.browser.model.AiTrace.log("MEDIA_ENHANCE", "disabled by global AI master switch")
            teardownScope.launch {
                sessionMutex.withLock {
                    if (!aiFeaturesEnabled) releaseSessionLocked()
                }
            }
        } else if (_status.value == MediaEnhancementStatus.DISABLED_BY_AI_TOGGLE) {
            _status.value = MediaEnhancementStatus.IDLE
            com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = MediaEnhancementStatus.IDLE.label
        }
    }

    private val prefs by lazy { appContext.getSharedPreferences("media_enhance_prefs", Context.MODE_PRIVATE) }

    /** Probes device & module readiness without downloading models or allocating a GPU session. */
    suspend fun checkAvailability(): MediaEnhancementStatus = withContext(Dispatchers.IO) {
        if (!aiFeaturesEnabled) {
            _status.value = MediaEnhancementStatus.DISABLED_BY_AI_TOGGLE
            return@withContext _status.value
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            prefs.getString("unsupported_fp", null) == Build.FINGERPRINT
        ) {
            _status.value = MediaEnhancementStatus.UNSUPPORTED
            com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = MediaEnhancementStatus.UNSUPPORTED.label
            return@withContext _status.value
        }
        val myGen = sessionGen.current()
        try {
            val c = getOrCreateClient() ?: run {
                _status.value = MediaEnhancementStatus.UNSUPPORTED
                return@withContext _status.value
            }
            val supported = suspendCancellableCoroutine { cont ->
                c.isDeviceSupported()
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
            }
            if (!sessionGen.isCurrent(myGen) || !aiFeaturesEnabled) return@withContext _status.value
            if (!supported) {
                prefs.edit().putString("unsupported_fp", Build.FINGERPRINT).apply()
                _status.value = MediaEnhancementStatus.UNSUPPORTED
                com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = MediaEnhancementStatus.UNSUPPORTED.label
                com.substream.browser.model.AiTrace.log("MEDIA_ENHANCE", "unsupported on this device (cached)")
                return@withContext _status.value
            }
            val installed = suspendCancellableCoroutine { cont ->
                c.isModuleInstalled()
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
            }
            if (!sessionGen.isCurrent(myGen) || !aiFeaturesEnabled) return@withContext _status.value
            val next = if (installed) MediaEnhancementStatus.READY else MediaEnhancementStatus.MODULE_NOT_INSTALLED
            _status.value = next
            com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = next.label
            com.substream.browser.model.AiTrace.log("MEDIA_ENHANCE", "status=${next.label}")
            next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (sessionGen.isCurrent(myGen)) {
                _status.value = MediaEnhancementStatus.ERROR
                com.substream.browser.model.AiTrace.lastMediaEnhanceStatus = MediaEnhancementStatus.ERROR.label
                com.substream.browser.model.AiTrace.log("MEDIA_ENHANCE_ERR", "${e.javaClass.simpleName}: ${e.message?.take(80)}")
            }
            _status.value
        }
    }

    /** Enhances a static bitmap (tonemap + deblur/denoise + optional upscale). Returns null if disabled/unsupported. */
    suspend fun enhanceBitmap(
        bitmap: Bitmap,
        tonemap: Boolean = true,
        deblur: Boolean = true,
        upscale: Boolean = false,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!aiFeaturesEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
        val myGen = sessionGen.current()
        sessionMutex.withLock {
            if (!aiFeaturesEnabled || !sessionGen.isCurrent(myGen)) return@withContext null
            try {
                val options = EnhancementOptions(
                    width = bitmap.width,
                    height = bitmap.height,
                    enhancementMode = EnhancementMode.BITMAP,
                    isTonemappingEnabled = tonemap,
                    isDeblurAndDenoisePhotoEnabled = deblur,
                    isUpscalePhotoEnabled = upscale,
                )
                val active = getOrCreateSessionLocked(options) ?: return@withContext null
                if (!aiFeaturesEnabled || !sessionGen.isCurrent(myGen)) return@withContext null
                suspendCancellableCoroutine { cont ->
                    val cb = object : EnhancementCallback {
                        override fun onBitmapProcessed(bitmap: Bitmap) {
                            if (cont.isActive) cont.resume(bitmap)
                        }

                        override fun onError(statusCode: Int) {
                            if (cont.isActive) cont.resumeWithException(IllegalStateException("enhance error=$statusCode"))
                        }

                        override fun onSurfaceProcessed(timestamp: Long) {}
                        override fun onCancelled(statusCode: Int) {
                            if (cont.isActive) cont.cancel()
                        }
                    }
                    active.process(bitmap, options, cb)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.substream.browser.model.AiTrace.log("MEDIA_ENHANCE_ERR", "${e.javaClass.simpleName}: ${e.message?.take(80)}")
                null
            }
        }
    }

    suspend fun release() {
        sessionGen.next()
        sessionMutex.withLock {
            releaseSessionLocked()
        }
    }

    private fun getOrCreateClient(): EnhancementClient? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return client ?: Enhancement.getClient(appContext).also { client = it }
    }

    private suspend fun getOrCreateSessionLocked(options: EnhancementOptions): EnhancementSession? {
        val current = session
        if (current != null && sessionWidth == options.width && sessionHeight == options.height) {
            return current
        }
        releaseSessionLocked()
        val c = getOrCreateClient() ?: return null
        return withTimeoutOrNull(SESSION_CREATE_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : EnhancementSessionCallback {
                        override fun onSessionCreated(session: EnhancementSession) {
                            this@MediaEnhancementManager.session = session
                            sessionWidth = options.width
                            sessionHeight = options.height
                            if (cont.isActive) cont.resume(session)
                        }

                        override fun onSessionCreationFailed(status: Status) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException("session failed: ${status.statusMessage} (${status.statusCode})"),
                                )
                            }
                        }

                        override fun onSessionDestroyed() {
                            session = null
                            sessionWidth = 0
                            sessionHeight = 0
                        }

                        override fun onSessionDisconnected(status: Status) {
                            session = null
                            sessionWidth = 0
                            sessionHeight = 0
                        }
                    }
                    c.createSession(options, cb).addOnFailureListener(callbackExecutor) { err ->
                        if (cont.isActive) cont.resumeWithException(err)
                    }
                }
            }
        }
    }

    private fun releaseSessionLocked() {
        val s = session
        session = null
        sessionWidth = 0
        sessionHeight = 0
        if (s != null) runCatching { s.release() }
    }

    companion object {
        private const val SESSION_CREATE_TIMEOUT_MS = 10_000L
    }
}
