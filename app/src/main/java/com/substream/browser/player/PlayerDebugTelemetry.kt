package com.substream.browser.player

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale

/**
 * Samples live video/audio decoder, FPS, CPU, and RAM telemetry for VideoDebugHud.
 */
@OptIn(UnstableApi::class)
internal class PlayerDebugTelemetry(private val appContext: Context) {
    private var lastSampleWallMs = 0L
    private var lastSampleCpuMs = 0L
    private var lastSampleRenderedFrames = 0

    fun resetBaselines() {
        lastSampleWallMs = 0L
        lastSampleCpuMs = 0L
        lastSampleRenderedFrames = 0
    }

    fun shouldSample(nowWallMs: Long): Boolean = nowWallMs - lastSampleWallMs >= 1000L

    fun sample(
        exoPlayer: ExoPlayer,
        prev: VideoDebugStats,
        nowWallMs: Long,
        activeVideoDecoderName: String,
        activeAudioDecoderName: String,
        timeToFirstFrameMs: Long,
        rebufferCount: Int,
        totalRebufferMs: Long,
    ): VideoDebugStats {
        val vf = exoPlayer.videoFormat
        val af = exoPlayer.audioFormat
        val vCounters = exoPlayer.videoDecoderCounters
        val res = if (vf != null && vf.width > 0 && vf.height > 0) "${vf.width}x${vf.height}" else prev.resolution
        val fpsStr = if (vf != null && vf.frameRate > 0f) String.format(Locale.US, "%.2f fps", vf.frameRate) else prev.fps
        val vCodec = vf?.codecs?.takeIf { it.isNotBlank() }
            ?: vf?.sampleMimeType?.substringAfter('/')?.uppercase()
            ?: prev.videoCodec
        val aCodec = if (af != null) {
            buildString {
                val c = af.codecs?.takeIf { it.isNotBlank() } ?: af.sampleMimeType?.substringAfter('/') ?: "—"
                append(c)
                if (af.sampleRate > 0) append(" · ${af.sampleRate / 1000}kHz")
                if (af.channelCount > 0) append(" · ${af.channelCount}ch")
            }
        } else prev.audioCodec
        val colorStr = if (vf != null) formatColorInfo(vf.colorInfo) else prev.colorInfo
        val bitrateKbps = if (vf != null && vf.bitrate > 0) vf.bitrate / 1000 else prev.bitrateKbps

        val nowCpuMs = Process.getElapsedCpuTime()
        val wallDelta = (nowWallMs - lastSampleWallMs).coerceAtLeast(1L)
        val cpuPct = if (lastSampleWallMs > 0L && nowWallMs > lastSampleWallMs) {
            val cpuDelta = (nowCpuMs - lastSampleCpuMs).coerceAtLeast(0L)
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((cpuDelta * 100L) / (wallDelta * cores)).toInt().coerceIn(0, 100)
        } else 0
        val curRendered = vCounters?.renderedOutputBufferCount ?: prev.renderedFrames
        val frameDelta = if (lastSampleWallMs > 0L) (curRendered - lastSampleRenderedFrames).coerceAtLeast(0) else 0
        val rFps = if (lastSampleWallMs > 0L && nowWallMs > lastSampleWallMs) ((frameDelta * 1000L) / wallDelta).toInt() else 0
        lastSampleRenderedFrames = curRendered
        lastSampleWallMs = nowWallMs
        lastSampleCpuMs = nowCpuMs

        val rt = Runtime.getRuntime()
        val javaUsedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt()
        val nativeUsedMb = (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).toInt()
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val availMb = (mi.availMem / (1024L * 1024L)).toInt()

        return VideoDebugStats(
            resolution = res, fps = fpsStr,
            droppedFrames = vCounters?.droppedBufferCount ?: prev.droppedFrames,
            renderedFrames = curRendered,
            videoCodec = vCodec, videoDecoder = activeVideoDecoderName,
            audioCodec = aCodec, audioDecoder = activeAudioDecoderName,
            colorInfo = colorStr, bitrateKbps = bitrateKbps,
            cpuPercent = cpuPct, appRamMb = javaUsedMb + nativeUsedMb, availRamMb = availMb,
            timeToFirstFrameMs = timeToFirstFrameMs, rebufferCount = rebufferCount, totalRebufferMs = totalRebufferMs,
            renderedFps = rFps, framesChanging = frameDelta > 0,
        )
    }

    private fun formatColorInfo(ci: ColorInfo?): String {
        if (ci == null) return "SDR (default)"
        val space = when (ci.colorSpace) {
            C.COLOR_SPACE_BT709 -> "BT.709"
            C.COLOR_SPACE_BT601 -> "BT.601"
            C.COLOR_SPACE_BT2020 -> "BT.2020"
            else -> "Std"
        }
        val transfer = when (ci.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG HDR"
            C.COLOR_TRANSFER_SDR -> "SDR"
            C.COLOR_TRANSFER_SRGB -> "sRGB"
            else -> "SDR"
        }
        val depth = if (ci.lumaBitdepth > 0) " · ${ci.lumaBitdepth}-bit" else ""
        return "$space / $transfer$depth"
    }
}
