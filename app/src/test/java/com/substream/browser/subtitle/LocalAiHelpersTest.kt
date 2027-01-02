package com.substream.browser.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: Pure JVM tests for LocalLlmTranslator and WhisperSubtitleEngine text/RMS helpers. */
class LocalAiHelpersTest {

    @Test fun stripThinkTagsRemovesQwen3ReasoningBlock() {
        val raw = "<think>\nLet me translate carefully.\n</think>\n[1] مرحبا\n[2] كيف حالك؟"
        assertEquals("[1] مرحبا\n[2] كيف حالك؟", LocalLlmTranslator.stripThinkTags(raw))
    }

    @Test fun parseNumberedLinesHandlesBracketsAndFallback() {
        val numbered = LocalLlmTranslator.parseNumberedLines(
            "<think>ok</think>\n[1] Hello\n2) World\n[3] Done",
            expectedCount = 3,
        )
        assertEquals(mapOf(1 to "Hello", 2 to "World", 3 to "Done"), numbered)

        val unnumbered = LocalLlmTranslator.parseNumberedLines("Line A\nLine B", expectedCount = 2)
        assertEquals(mapOf(1 to "Line A", 2 to "Line B"), unnumbered)
    }

    @Test fun parseNumberedLinesRejectsRepetitiveLoop() {
        val looped = "[1] انت بس، فريق! نحن نحن نحن نحن نحن نحن\n[2] مرحبا بك"
        val parsed = LocalLlmTranslator.parseNumberedLines(looped, expectedCount = 2)
        assertEquals(mapOf(2 to "مرحبا بك"), parsed)
    }

    @Test fun parseNumberedLinesRejectsWrongScriptForArabic() {
        val mixed = "[1] 我是学生\n[2] Привет мир\n[3] Good morning\n[4] صباح الخير"
        val parsed = LocalLlmTranslator.parseNumberedLines(mixed, expectedCount = 4, targetLangCode = "ar")
        assertEquals(mapOf(4 to "صباح الخير"), parsed)
    }

    @Test fun whisperCleanTextRemovesNoiseTags() {
        assertEquals("", WhisperSubtitleEngine.cleanWhisperText("[BLANK_AUDIO]"))
        assertEquals("Hello there", WhisperSubtitleEngine.cleanWhisperText("  [MUSIC] Hello there [APPLAUSE] "))
    }

    @Test fun whisperComputeRmsDistinguishesSilenceFromSpeech() {
        val silent = ShortArray(400) { 10 }
        val speech = ShortArray(400) { 2000 }
        assertTrue(WhisperSubtitleEngine.computeRms(silent) < 60.0)
        assertTrue(WhisperSubtitleEngine.computeRms(speech) > 1000.0)
    }

    @Test fun aiTraceResetSessionKeepsWarmEngineState() {
        com.substream.browser.model.AiTrace.debugEnabled = true
        com.substream.browser.model.AiTrace.recordLlmReady("Qwen3-0.6B.litertlm", "GPU (OpenCL)")
        com.substream.browser.model.AiTrace.recordLlmWindow(ok = true, elapsedMs = 4000L, thinkOn = false)
        com.substream.browser.model.AiTrace.recordWhisperModel("ggml-base.bin", threads = 4)
        com.substream.browser.model.AiTrace.recordWhisperWindow(processingMs = 3500L, durationMs = 15000L)

        com.substream.browser.model.AiTrace.resetSession()
        val snap = com.substream.browser.model.AiTrace.snapshot.value
        assertEquals("Qwen3-0.6B.litertlm", snap.llmModel)
        assertEquals("GPU", snap.llmDeviceKind)
        assertEquals(com.substream.browser.model.AiRunState.ON_HOLD, snap.llmState)
        assertEquals(0, snap.llmOkWindows)
        assertEquals(0L, snap.llmLastMs)
        assertEquals("ggml-base.bin", snap.whisperModel)
        assertEquals(0, snap.whisperWindows)
        assertEquals(0L, snap.whisperLastMs)
    }

    @Test fun aiTraceDebugOffIsZeroOpAndStressPcmValid() {
        com.substream.browser.model.AiTrace.debugEnabled = true
        com.substream.browser.model.AiTrace.resetSession()
        com.substream.browser.model.AiTrace.debugEnabled = false
        com.substream.browser.model.AiTrace.recordLlmWindow(ok = true, elapsedMs = 1234L, thinkOn = false)
        assertEquals(1, com.substream.browser.model.AiTrace.snapshot.value.llmOkWindows)
        assertEquals(1234L, com.substream.browser.model.AiTrace.snapshot.value.llmLastMs)

        val pcm = WhisperSubtitleEngine.generateDifficultStressPcm(5)
        assertEquals(80_000, pcm.size)
        assertTrue(WhisperSubtitleEngine.computeRms(pcm) > 500.0)
    }

    @Test fun whisperFiltersHallucinationsAndLoops() {
        assertEquals("", WhisperSubtitleEngine.cleanWhisperText("Thank you for watching!"))
        assertEquals("", WhisperSubtitleEngine.cleanWhisperText("Subtitles by Amara.org"))
        assertEquals("", WhisperSubtitleEngine.cleanWhisperText("you you you you you"))
        assertEquals("Let's go home now.", WhisperSubtitleEngine.cleanWhisperText("Let's go home now."))
    }

    @Test fun googleTranslatorCooldownBreakerTripsAndExpires() {
        var now = 1_000_000L
        val tr = KeylessGoogleTranslator(okhttp3.OkHttpClient(), clockMs = { now })
        assertEquals(false, tr.isCoolingDown())
        tr.tripCooldown("HTTP 429")
        assertTrue(tr.isCoolingDown())
        now += 5 * 60_000L + 1L
        assertEquals(false, tr.isCoolingDown())
    }

    @Test fun localSubtitleMatcherFindsIsoAndSubfolderMatches() {
        val exact = LocalSubtitleMatcher.matchSubtitleFileName("Movie.2025", "Movie.2025.srt")
        assertEquals("srt", exact?.format)
        assertEquals("und", exact?.langCode)

        val iso3 = LocalSubtitleMatcher.matchSubtitleFileName("Episode_01", "Episode_01.ara.vtt", "subs")
        assertEquals("vtt", iso3?.format)
        assertEquals("ar", iso3?.langCode)
        assertEquals("subs/Episode_01.ara.vtt (AR)", iso3?.displayLabel)

        val iso2 = LocalSubtitleMatcher.matchSubtitleFileName("Episode_01", "Episode_01.en-US.ass", "Subtitle")
        assertEquals("ass", iso2?.format)
        assertEquals("en", iso2?.langCode)

        assertEquals(null, LocalSubtitleMatcher.matchSubtitleFileName("Episode_01", "Episode_02.en.srt"))
        assertEquals(null, LocalSubtitleMatcher.matchSubtitleFileName("Episode_01", "Episode_01.mp4"))
    }

    @Test fun videoStreamFormatterSortsAndFormatsDetailedInfo() {
        val oldLow = com.substream.browser.model.VideoStream(
            id = "1", url = "https://cdn.test/360.mp4", streamType = "mp4",
            source = "dom", height = 360, width = 640, score = 80, mediaLifecycle = 1,
        )
        val newHd = com.substream.browser.model.VideoStream(
            id = "2", url = "https://cdn.test/1080.m3u8", streamType = "hls",
            source = "webrequest", height = 1080, width = 1920, score = 120, mediaLifecycle = 2, isPlaying = true,
        )
        val sorted = com.substream.browser.player.VideoStreamFormatter.sortForPicker(listOf(oldLow, newHd))
        assertEquals("2", sorted.first().id)
        assertEquals("Video: 1080p HLS", com.substream.browser.player.VideoStreamFormatter.buttonLabel(newHd, detailed = true))
        assertEquals("Video: HLS", com.substream.browser.player.VideoStreamFormatter.buttonLabel(newHd, detailed = false))
    }

    @Test fun browserShieldAndFilterPickerWork() {
        assertTrue(com.substream.browser.browser.BrowserShield.isExternalAppLaunch("intent://foo#Intent;end"))
        assertTrue(com.substream.browser.browser.BrowserShield.isExternalAppLaunch("https://play.google.com/store/apps/details?id=x"))
        assertEquals(false, com.substream.browser.browser.BrowserShield.isExternalAppLaunch("https://example.com/watch"))
        assertTrue(com.substream.browser.browser.BrowserShield.isPopupAllowed("https://sub.example.com/v", setOf("example.com")))
        assertTrue(com.substream.browser.browser.BrowserShield.shouldClearStreamsOnUrlChange("https://site.com/ep1", "https://site.com/ep2"))
        assertEquals(false, com.substream.browser.browser.BrowserShield.shouldClearStreamsOnUrlChange("https://site.com/ep1", "https://site.com/ep1#t=10"))

        val master = com.substream.browser.model.VideoStream(id = "m", url = "https://cdn.test/master.m3u8", streamType = "hls")
        val variant = com.substream.browser.model.VideoStream(id = "v", url = "https://cdn.test/720p.m3u8", streamType = "hls")
        val filtered = com.substream.browser.player.VideoStreamFormatter.filterForPicker(listOf(master, variant), hideAudioLessM3u8 = true)
        assertEquals(listOf("m"), filtered.map { it.id })
    }

    @Test fun subtitleCharsetLintAndFpsWork() {
        val win1256Bytes = "مرحبا".toByteArray(java.nio.charset.Charset.forName("windows-1256"))
        assertEquals("مرحبا", SubtitleCharsetDecoder.decodeBytes(win1256Bytes))

        val rawCues = listOf(
            com.substream.browser.model.SubtitleCue(1, 1000L, 2500L, "A"),
            com.substream.browser.model.SubtitleCue(2, 2000L, 2100L, "B"),
        )
        val (linted, fixedCount) = SubtitleCleaner.lintTimings(rawCues)
        assertTrue(fixedCount >= 1)
        assertTrue(linted[0].endMs <= linted[1].startMs)

        val scaled = SubtitleCleaner.convertFps(listOf(com.substream.browser.model.SubtitleCue(1, 25000L, 26000L, "X")), 25.0, 23.976)
        assertTrue(scaled[0].startMs > 25000L)
    }

    @Test fun speechVadDetectorDistinguishesSilenceFromSpeech() {
        val silence = ShortArray(16_000) { 5 }
        assertEquals(false, SpeechVadDetector.assessWindow(silence).hasSpeech)

        val speechLike = ShortArray(32_000) { i ->
            if (i < 22_000) (kotlin.math.sin(i * 0.14) * 3500.0).toInt().toShort() else 10
        }
        val vad = SpeechVadDetector.assessWindow(speechLike)
        assertTrue(vad.hasSpeech)
        assertTrue(vad.suggestedSplitSample != null)
    }

    @Test fun inputSecurityGuardBlocksUnsafeUrlsAndTraversal() {
        assertTrue(com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl("https://cdn.example.com/v.mp4"))
        assertTrue(com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl("blob:https://example.com/123"))
        assertEquals(false, com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl("file:///etc/passwd"))
        assertEquals(false, com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl("javascript:alert(1)"))
        assertEquals(false, com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl("content://com.android.contacts/data"))

        val capped = com.substream.browser.data.InputSecurityGuard.sanitizeSubtitlePayload("a".repeat(200), maxChars = 50)
        assertEquals(50, capped?.length)

        val base = java.io.File("/tmp/substream_test_base")
        val safe = com.substream.browser.data.InputSecurityGuard.safeChildFile(base, "../../etc/passwd.mp4")
        assertTrue(safe.canonicalPath.startsWith(base.canonicalFile.path))
    }

    @Test fun logSanitizerRedactsAllPrivateSchemesAndPaths() {
        val sample = "url=https://secret.example.com/movie.mp4 " +
            "doc=content://com.android.externalstorage/SecretMovie.mkv " +
            "loc=local://123/SecretShow.mp4 " +
            "mag=magnet:?xt=urn:btih:1234567890abcdef&dn=SecretMovie " +
            "path=/storage/emulated/0/Movies/SecretMovie.mp4"
        val redacted = com.substream.browser.data.LogSanitizer.redactUrls(sample)
        assertEquals(false, redacted.contains("secret.example.com"))
        assertEquals(false, redacted.contains("SecretMovie"))
        assertEquals(false, redacted.contains("SecretShow"))
        assertEquals(false, redacted.contains("1234567890abcdef"))
        assertTrue(redacted.contains("[hidden-url"))
        assertTrue(redacted.contains("[hidden-magnet]"))
        assertTrue(redacted.contains("[hidden-path]"))
    }

    @Test fun canonicalStreamKeyStripsEphemeralPollingParams() {
        val a = com.substream.browser.data.InputSecurityGuard.canonicalStreamKey(
            "https://live.example.com/ch1/index.m3u8?token=abc&_t=1001&seq=42"
        )
        val b = com.substream.browser.data.InputSecurityGuard.canonicalStreamKey(
            "https://live.example.com/ch1/index.m3u8?seq=43&token=abc&_t=1002"
        )
        val c = com.substream.browser.data.InputSecurityGuard.canonicalStreamKey(
            "https://live.example.com/ch2/index.m3u8?token=abc"
        )
        assertEquals(a, b)
        assertTrue(a != c)
    }

    @Test fun adaptiveBufferControllerScalesWithNetworkSpeedAndAiSpeed() {
        val slow = com.substream.browser.player.AdaptiveBufferController.compute(
            com.substream.browser.player.AdaptiveBufferController.Inputs(
                downloadSpeedBps = 1_500_000L,
                streamBitrateBps = 2_000_000L,
                playbackSpeed = 2.0f,
                llmAvgMs = 2000L,
                whisperSpeedRatio = 1.0f,
                isTranslating = true,
                isWhisperActive = true,
            ),
        )
        val fast = com.substream.browser.player.AdaptiveBufferController.compute(
            com.substream.browser.player.AdaptiveBufferController.Inputs(
                downloadSpeedBps = 50_000_000L,
                streamBitrateBps = 2_000_000L,
                playbackSpeed = 1.0f,
                llmAvgMs = 300L,
                whisperSpeedRatio = 0.2f,
                isTranslating = false,
                isWhisperActive = false,
            ),
        )
        assertTrue(slow.targetBufferSec > fast.targetBufferSec)
        assertTrue(slow.resumeThresholdSec > fast.resumeThresholdSec)
    }

    @Test fun sampleSitesStreamFormattingAndCanonicalization() {
        val hlsEyevinn = com.substream.browser.model.VideoStream(
            id = "v1", url = "https://maitv-vod.lab.eyevinn.technology/VINN.mp4/master.m3u8",
            streamType = "hls", source = "dom-link", evidence = "dom-video", label = "Eyevinn Master", height = 576,
        )
        val dashEyevinn = com.substream.browser.model.VideoStream(
            id = "v2", url = "https://live.unified-streaming.com/scte35/scte35.isml/.mpd?mpd_profile=urn:dvb:dash:profile:dvb-dash:2014",
            streamType = "dash", source = "dom-link", evidence = "dom-video", label = "Unified DASH",
        )
        val mkvSample = com.substream.browser.model.VideoStream(
            id = "v3", url = "https://filesamples.com/samples/video/mkv/sample_1280x720.mkv",
            streamType = "mkv", source = "dom-link", evidence = "dom-video", label = "sample_1280x720.mkv", height = 720,
        )
        val torrentMagnet = com.substream.browser.model.VideoStream(
            id = "v4", url = "magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10&dn=Sintel",
            streamType = "torrent", source = "dom-torrent", evidence = "dom-video", label = "Sintel",
        )
        assertEquals("Video: 576p HLS", com.substream.browser.player.VideoStreamFormatter.buttonLabel(hlsEyevinn, true))
        assertEquals("Video: DASH", com.substream.browser.player.VideoStreamFormatter.buttonLabel(dashEyevinn, true))
        assertEquals("Video: 720p MKV", com.substream.browser.player.VideoStreamFormatter.buttonLabel(mkvSample, true))
        assertEquals("Sintel [MAGNET]", com.substream.browser.player.VideoStreamFormatter.dropdownTitle(torrentMagnet, true))
    }

    @Test fun adaptiveBufferEwmaAnd75_25Split() {
        val prev = 10_000_000L
        val afterDrop = com.substream.browser.player.AdaptiveBufferController.smoothBandwidthBps(prev, 2_000_000L)
        val afterRise = com.substream.browser.player.AdaptiveBufferController.smoothBandwidthBps(prev, 18_000_000L)
        // Asymmetric EWMA: drop (alpha=0.40 -> 6.8M) moves 2x farther from prev than equal-magnitude rise (alpha=0.20 -> 11.6M)
        assertTrue((prev - afterDrop) > (afterRise - prev))

        val single = com.substream.browser.player.AdaptiveBufferController.compute(
            com.substream.browser.player.AdaptiveBufferController.Inputs(
                downloadSpeedBps = 2_000_000L,
                streamBitrateBps = 4_000_000L,
                playbackSpeed = 1.0f,
                llmAvgMs = 0L,
                whisperSpeedRatio = 0.2f,
                isTranslating = false,
                isWhisperActive = false,
                hasCompanionAudio = false,
            ),
        )
        assertEquals(single.targetBufferSec, single.frontBufferSec + single.backBufferSec)
        assertTrue(single.frontBufferSec >= single.backBufferSec)

        val demuxed = com.substream.browser.player.AdaptiveBufferController.compute(
            com.substream.browser.player.AdaptiveBufferController.Inputs(
                downloadSpeedBps = 2_000_000L,
                streamBitrateBps = 4_000_000L,
                playbackSpeed = 1.0f,
                llmAvgMs = 0L,
                whisperSpeedRatio = 0.2f,
                isTranslating = false,
                isWhisperActive = false,
                hasCompanionAudio = true,
            ),
        )
        assertTrue(demuxed.targetBufferSec <= single.targetBufferSec)
        assertEquals(demuxed.targetBufferSec, demuxed.frontBufferSec + demuxed.backBufferSec)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun dynamicLoadControlForwardsAllDefaultMethods() {
        val base = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(60_000, 600_000, 2_500, 5_000)
            .setBackBuffer(30_000, true)
            .build()
        val ctrl = com.substream.browser.player.DynamicLoadControl(base) { 180 }
        val pid = androidx.media3.exoplayer.analytics.PlayerId.UNSET
        assertEquals(30_000_000L, ctrl.getBackBufferDurationUs(pid))
        assertTrue(ctrl.retainBackBufferFromKeyframe(pid))
        ctrl.onPrepared(pid)
        ctrl.getAllocator(pid)
        ctrl.onStopped(pid)
        ctrl.onReleased(pid)
    }

    @Test fun translationDotResolverCoversAllEngines() {
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.READY,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.ONLINE_GOOGLE,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = true,
                isGoogleCoolingDown = false,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.BUSY,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.ONLINE_GOOGLE,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = true,
                isGoogleCoolingDown = true,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.UNAVAILABLE,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.ONLINE_GOOGLE,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = false,
                isGoogleCoolingDown = false,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.READY,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.OFFLINE_MLKIT,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = false,
                isGoogleCoolingDown = false,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.IDLE,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.LOCAL_LLM_LITERT,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = true,
                isGoogleCoolingDown = false,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.READY,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.LOCAL_LLM_LITERT,
                com.substream.browser.model.AiRunState.ON_HOLD,
                isNetworkOnline = false,
                isGoogleCoolingDown = false,
            ),
        )
        assertEquals(
            com.substream.browser.player.TranslationDotStatus.READY,
            com.substream.browser.player.TranslationDotResolver.resolve(
                com.substream.browser.data.TranslationEngineMode.AUTO_FALLBACK,
                com.substream.browser.model.AiRunState.IDLE,
                isNetworkOnline = true,
                isGoogleCoolingDown = false,
            ),
        )
    }
}
