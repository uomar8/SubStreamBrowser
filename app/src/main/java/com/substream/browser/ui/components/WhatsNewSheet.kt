package com.substream.browser.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * AI-NOTE: First-run onboarding & "What's New" sheet (ROADMAP Tier B9).
 * Triggered once per versionName via SettingsRepository.lastSeenVersion.
 */
@Composable
fun WhatsNewDialog(
    versionName: String,
    isFirstRun: Boolean,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (isFirstRun) "Welcome to SubStream v$versionName" else "What's New in v$versionName",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val bullets = if (isFirstRun) {
                    listOf(
                        "Browse any site and tap the detected-video chip to play with dual subtitles.",
                        "Translate subtitles online (keyless) or 100% offline with ML Kit or Local LLM.",
                        "Download Whisper Tiny (75 MB) in Settings for silent video-to-subtitle ASR.",
                        "Use the Library tab for Bookmarks, History, Downloads, and Local Videos.",
                    )
                } else {
                    listOf(
                        "Local LLM fixed: switched to .litertlm models (Qwen 2.5 1.5B & Qwen 3 0.6B). Delete old .task files in Settings → On-Device AI Models.",
                        "Whisper Offline ASR fixed: supports float+PCM16 audio and displays live captions immediately.",
                        "Detected-video chip on the Browser bar + global download progress bar.",
                        "Library: Continue Watching, sort & compact/card view, Undo snackbar on delete.",
                        "Arabic RTL strings + predictive back support.",
                    )
                }
                bullets.forEach { line ->
                    Text(
                        text = "• $line",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Got it") }
        },
    )
}
