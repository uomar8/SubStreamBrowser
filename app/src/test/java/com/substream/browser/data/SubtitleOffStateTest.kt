package com.substream.browser.data

import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleOffStateTest {

    private fun sub(id: String, lang: String = "en", isDefault: Boolean = false) = SubtitleTrack(
        id = id,
        url = "https://example.com/$id.vtt",
        label = id,
        lang = lang,
        format = "vtt",
        source = "dom-track",
        isDefault = isDefault,
    )

    @Test fun bestSubtitle_returnsNullWhenDisabledByUser() {
        val state = MediaSessionState(
            subtitles = listOf(sub("en1", isDefault = true)),
            selectedSubtitleId = "en1",
            subtitlesDisabledByUser = true,
        )
        assertNull(state.bestSubtitle)
    }

    @Test fun selectSubtitleNull_disablesAndClearsSelection() {
        val repo = MediaSessionRepository()
        repo.mergeExtractedMedia(emptyList(), listOf(sub("en1", isDefault = true)), "ok")
        assertNotNull(repo.state.value.bestSubtitle)

        repo.selectSubtitle(null)
        assertTrue(repo.state.value.subtitlesDisabledByUser)
        assertNull(repo.state.value.selectedSubtitleId)
        assertNull(repo.state.value.bestSubtitle)
    }

    @Test fun mergeExtractedMedia_doesNotReEnableWhenDisabledByUser() {
        val repo = MediaSessionRepository()
        repo.selectSubtitle(null)
        repo.mergeExtractedMedia(emptyList(), listOf(sub("en1", isDefault = true)), "ok")
        assertTrue(repo.state.value.subtitlesDisabledByUser)
        assertNull(repo.state.value.selectedSubtitleId)
        assertNull(repo.state.value.bestSubtitle)
    }

    @Test fun selectSubtitleId_and_clearDetections_resetDisabledFlag() {
        val repo = MediaSessionRepository()
        repo.mergeExtractedMedia(emptyList(), listOf(sub("en1")), "ok")
        repo.selectSubtitle(null)
        assertTrue(repo.state.value.subtitlesDisabledByUser)

        repo.selectSubtitle("en1")
        assertFalse(repo.state.value.subtitlesDisabledByUser)
        assertEquals("en1", repo.state.value.selectedSubtitleId)

        repo.selectSubtitle(null)
        assertTrue(repo.state.value.subtitlesDisabledByUser)

        repo.clearDetections()
        assertFalse(repo.state.value.subtitlesDisabledByUser)
    }
}
