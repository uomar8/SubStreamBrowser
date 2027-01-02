package com.substream.browser.data

import java.io.File

data class TorrentFileEntry(
    val index: Int,
    val name: String,
    val sizeBytes: Long,
    val doneBytes: Long,
    val isVideo: Boolean,
    val isSubtitle: Boolean,
    val isSelected: Boolean = false,
    val isReady: Boolean = false,
)

data class TorrentReadyFile(
    val file: File,
    val title: String,
    val isVideo: Boolean,
    val isPrimary: Boolean = false,
    val lang: String = "und",
    val format: String = "srt",
    val streamUrl: String? = null,
    val videoCount: Int = 1,
    val shouldAutoPlay: Boolean = false,
)

data class TorrentSessionState(
    val id: String,
    val title: String,
    val progress: Float = 0f,
    val bufferProgress: Float = 0f,
    val downloadRateKb: Int = 0,
    val numPeers: Int = 0,
    val videoFilePath: String? = null,
    val statusText: String = "Fetching metadata…",
    val isReadyToPlay: Boolean = false,
    val sourceUri: String = "",
    val videoCount: Int = 0,
    val files: List<TorrentFileEntry> = emptyList(),
)
