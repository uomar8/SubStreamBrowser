package com.substream.browser.player

import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.substream.browser.SubStreamApp

/**
 * Thin [MediaSessionService] exposing the process-scoped [PlayerEngine]'s [MediaSession]
 * so system Output Switcher, lock screen, and external MediaControllers can control
 * local and Cast playback even when the Activity is backgrounded.
 */
class SubStreamMediaSessionService : MediaSessionService() {

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val app = application as? SubStreamApp ?: return null
        if (!app.isContainerInitialized() || !app.container.isPlayerEngineInitialized()) return null
        return app.container.playerEngine.activeMediaSession()
    }
}
