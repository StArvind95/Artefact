package com.chethan616.clearpdf.calls

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

/** Lists everything in the Calls folder, with play and delete. */
class CallsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = scheme) { CallsScreen(onBack = { finish() }) }
        }
    }
}

/** Plays one recording at a time. */
private class CallPlayer {
    private var player: MediaPlayer? = null

    fun play(file: File, onFinished: () -> Unit): Boolean {
        stop()
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { onFinished() }
            p.prepare()
            p.start()
            player = p
            true
        } catch (e: Exception) {
            p.release()
            false
        }
    }

    fun stop() {
        player?.let { p ->
            runCatching { p.stop() }
            p.release()
        }
        player = null
    }
}

@Composable
private fun CallsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var recordings by remember { mutableStateOf(CallsStore.list(context)) }
    var playing by remember { mutableStateOf<File?>(null) }
    var toDelete by remember { mutableStateOf<CallRecording?>(null) }
    val player = remember { CallPlayer() }
    DisposableEffect(Unit) { onDispose { player.stop() } }

    Scaffold { inner ->
        Column(Modifier.padding(inner).fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("Calls", style = MaterialTheme.typography.titleLarge)
            }
            if (recordings.isEmpty()) {
                Text(
                    "No call recordings yet. In the Phone app, open a recorded call, tap Share, then choose Save to Calls.",
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            } else {
                LazyColumn {
                    items(recordings, key = { it.file.absolutePath }) { rec ->
                        val isPlaying = playing == rec.file
                        ListItem(
                            leadingContent = {
                                IconButton(onClick = {
                                    if (isPlaying) {
                                        player.stop()
                                        playing = null
                                    } else if (player.play(rec.file) { playing = null }) {
                                        playing = rec.file
                                    }
                                }) {
                                    Icon(
                                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                    )
                                }
                            },
                            headlineContent = { Text(rec.number) },
                            supportingContent = { Text(CallsStore.formatWhen(rec.whenMs)) },
                            trailingContent = {
                                IconButton(onClick = { toDelete = rec }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    toDelete?.let { rec ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete this recording?") },
            text = { Text("${rec.number}, ${CallsStore.formatWhen(rec.whenMs)}. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    if (playing == rec.file) {
                        player.stop()
                        playing = null
                    }
                    CallsStore.delete(rec.file)
                    recordings = CallsStore.list(context)
                    toDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
        )
    }
}
