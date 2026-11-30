package com.chethan616.clearpdf.calls

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Share target. In the Phone app: open a recorded call, tap Share, choose "Save to Calls".
 * The recording is copied into the private Calls folder and named
 * <caller number>_<date>_<time>.<ext>, using the call log to find the number.
 */
class SaveCallActivity : ComponentActivity() {

    private sealed interface UiState {
        object Working : UiState
        data class Saved(
            val file: File,
            val match: CallEntry?,
            val choices: List<CallEntry>,
        ) : UiState
        data class Failed(val message: String) : UiState
    }

    private var state: UiState by mutableStateOf<UiState>(UiState.Working)

    // Asked once. Whatever the answer, we go on: without call log access the file is saved as Unknown.
    private val askCallLog =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { importShared() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = scheme) { ResultDialog() }
        }
        if (savedInstanceState == null) {
            if (CallLogMatcher.hasPermission(this)) importShared()
            else askCallLog.launch(Manifest.permission.READ_CALL_LOG)
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUri(): Uri? {
        val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        return stream ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }

    private fun importShared() {
        val uri = sharedUri()
        if (uri == null) {
            state = UiState.Failed("No recording came with this share. Open the call in the Phone app and tap Share again.")
            return
        }
        lifecycleScope.launch {
            state = try {
                withContext(Dispatchers.IO) { saveRecording(uri) }
            } catch (e: Exception) {
                UiState.Failed("Couldn't save this recording: ${e.message ?: "unknown error"}")
            }
        }
    }

    private fun saveRecording(uri: Uri): UiState {
        val info = CallsStore.inspect(this, uri)
        val calls = CallLogMatcher.recent(this)
        val match = CallLogMatcher.bestMatch(calls, info.durationMs, info.recordedAtMs)
        val whenMs = match?.startMs ?: info.recordedAtMs ?: System.currentTimeMillis()
        val file = CallsStore.save(this, uri, match?.number.orEmpty(), whenMs, info.extension)
        return UiState.Saved(file, match, calls.take(6))
    }

    /** The user picked a different call: rename the file to that call's number and time. */
    private fun pick(call: CallEntry) {
        val current = state as? UiState.Saved ?: return
        lifecycleScope.launch {
            val renamed = withContext(Dispatchers.IO) {
                CallsStore.relabel(this@SaveCallActivity, current.file, call.number, call.startMs)
            }
            state = current.copy(file = renamed, match = call)
        }
    }

    private fun openCalls() {
        startActivity(Intent(this, CallsActivity::class.java))
        finish()
    }

    private fun describe(call: CallEntry): String {
        val who = listOfNotNull(
            call.name?.takeIf { it.isNotBlank() },
            call.number.takeIf { it.isNotBlank() },
        ).joinToString(" ").ifEmpty { "Unknown number" }
        val length = "${call.durationSec / 60}:${"%02d".format(call.durationSec % 60)}"
        return "$who, ${CallsStore.formatWhen(call.startMs)}, $length"
    }

    @Composable
    private fun ResultDialog() {
        val s = state
        var choosing by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { finish() },
            title = {
                Text(
                    when (s) {
                        is UiState.Saved -> "Saved to Calls"
                        is UiState.Failed -> "Couldn't save"
                        UiState.Working -> "Saving…"
                    }
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when (s) {
                        UiState.Working -> Text("Copying the recording and finding the call.")
                        is UiState.Failed -> Text(s.message)
                        is UiState.Saved -> SavedBody(s, choosing) { choosing = true }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { finish() }) { Text("Done") } },
            dismissButton = {
                if (s is UiState.Saved) {
                    TextButton(onClick = { openCalls() }) { Text("Open Calls") }
                }
            },
        )
    }

    @Composable
    private fun SavedBody(s: UiState.Saved, choosing: Boolean, onChoose: () -> Unit) {
        Text(s.file.name)
        Spacer(Modifier.height(8.dp))
        Text(
            when {
                s.match != null -> "Matched to ${describe(s.match)}."
                CallLogMatcher.hasPermission(this) -> "No matching call found, so the number is Unknown."
                else -> "Call log access is off, so the number is Unknown. Allow it in Settings to name recordings automatically."
            }
        )
        if (s.choices.isNotEmpty()) {
            if (!choosing) {
                TextButton(onClick = onChoose) { Text("Not the right call?") }
            } else {
                Spacer(Modifier.height(8.dp))
                s.choices.forEach { call ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { pick(call) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = call == s.match, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(describe(call))
                    }
                }
            }
        }
    }
}
