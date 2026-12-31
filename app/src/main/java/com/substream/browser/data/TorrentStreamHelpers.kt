package com.substream.browser.data

import java.io.File
import java.util.Locale

internal object TorrentStreamHelpers {
    val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "avi", "mov", "ts", "m4v")
    val SUBTITLE_EXTS = setOf("srt", "vtt", "ass", "ssa")
    val PUBLIC_BEST_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://tracker.bittor.pw:1337/announce",
        "udp://explodie.org:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
        "wss://tracker.openwebtorrent.com",
        "wss://tracker.btorrent.xyz",
    )

    fun safeTorrentChild(baseDir: File, rel: String): File? = runCatching {
        val baseCanon = baseDir.canonicalFile
        val target = File(baseCanon, rel).canonicalFile
        val prefix = baseCanon.path.trimEnd(File.separatorChar) + File.separatorChar
        if (target.path.startsWith(prefix)) target else null
    }.getOrNull()

    fun inferSubLang(name: String): String {
        val base = name.substringBeforeLast('.')
        val tail = base.substringAfterLast('.', "").lowercase(Locale.US)
        return if (tail.length in 2..3 && tail.all { it in 'a'..'z' }) tail else "und"
    }
}
