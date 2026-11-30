package com.chethan616.clearpdf.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.CallLog
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import java.io.File
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** One answered call from the phone's call log. */
data class CallEntry(
    val number: String,
    val startMs: Long,
    val durationSec: Long,
    val name: String?,
)

/** One recording saved in the Calls folder. */
data class CallRecording(
    val file: File,
    val number: String,
    val whenMs: Long,
)

/** What we can read from a shared audio file. */
data class AudioInfo(
    val durationMs: Long,
    val recordedAtMs: Long?,
    val extension: String,
)

/**
 * Files live in the app's private folder: filesDir/Calls.
 * Other apps (and file managers) can't read it.
 */
object CallsStore {

    fun dir(context: Context): File =
        File(context.filesDir, "Calls").also { it.mkdirs() }

    /** Newest call first. The file's modified time is set to the call's start time. */
    fun list(context: Context): List<CallRecording> =
        dir(context).listFiles().orEmpty()
            .filter { it.isFile }
            .map { CallRecording(it, it.name.substringBefore('_'), it.lastModified()) }
            .sortedByDescending { it.whenMs }

    /** Example: +15551234567_2026-11-30_14-05-12.m4a */
    fun buildName(number: String, whenMs: Long, extension: String): String {
        val who = number.filter { it.isDigit() || it == '+' }.ifEmpty { "Unknown" }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(whenMs))
        return "${who}_$stamp.$extension"
    }

    fun formatWhen(ms: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

    /** Copies the shared recording into the Calls folder. Call this off the main thread. */
    fun save(context: Context, source: Uri, number: String, whenMs: Long, extension: String): File {
        val target = uniqueFile(dir(context), buildName(number, whenMs, extension))
        val input = context.contentResolver.openInputStream(source)
            ?: throw IllegalStateException("The recording can't be opened.")
        input.use { src -> target.outputStream().use { dst -> src.copyTo(dst) } }
        target.setLastModified(whenMs)
        return target
    }

    /** Renames a saved recording after the user picks a different call. */
    fun relabel(context: Context, file: File, number: String, whenMs: Long): File {
        val name = buildName(number, whenMs, file.extension.ifEmpty { "m4a" })
        val target = uniqueFile(dir(context), name, ignore = file)
        if (target != file && !file.renameTo(target)) return file
        target.setLastModified(whenMs)
        return target
    }

    fun delete(file: File): Boolean = file.delete()

    /** Duration, recording time and file type of a shared audio file. */
    fun inspect(context: Context, uri: Uri): AudioInfo {
        var durationMs = 0L
        var recordedAt: Long? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            recordedAt = parseMetadataDate(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            )
        } catch (e: Exception) {
            // Unreadable metadata is fine: we fall back to the call log and the current time.
        } finally {
            runCatching { retriever.release() }
        }
        return AudioInfo(durationMs, recordedAt, extensionOf(context, uri))
    }

    fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun extensionOf(context: Context, uri: Uri): String {
        val fromName = displayName(context, uri)
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
        if (fromName != null) return fromName
        val mime = context.contentResolver.getType(uri).orEmpty()
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "m4a"
    }

    /** Media files store their creation time as 20261130T140512.000Z (UTC). */
    private fun parseMetadataDate(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        for (pattern in arrayOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'")) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.timeZone = TimeZone.getTimeZone("UTC")
                val time = format.parse(raw)?.time
                if (time != null && time > YEAR_2000_MS) return time // earlier means "not set"
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return null
    }

    private fun uniqueFile(dir: File, name: String, ignore: File? = null): File {
        val first = File(dir, name)
        if (!first.exists() || first == ignore) return first
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        for (i in 2..999) {
            val candidate = File(dir, if (ext.isEmpty()) "${base}_$i" else "${base}_$i.$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${base}_${System.currentTimeMillis()}.$ext")
    }

    private const val YEAR_2000_MS = 946_684_800_000L
}

/** Finds which call a recording belongs to, using the phone's call log. */
object CallLogMatcher {

    private const val SLACK_MS = 60_000L

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED

    /** Newest answered calls first. Empty if call log access wasn't allowed. */
    fun recent(context: Context, limit: Int = 30): List<CallEntry> {
        if (!hasPermission(context)) return emptyList()
        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.CACHED_NAME,
        )
        val calls = ArrayList<CallEntry>()
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                "${CallLog.Calls.DURATION} > 0", // missed and rejected calls have no recording
                null,
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && calls.size < limit) {
                    calls += CallEntry(
                        number = c.getString(0).orEmpty(),
                        startMs = c.getLong(1),
                        durationSec = c.getLong(2),
                        name = c.getString(3),
                    )
                }
            }
        } catch (e: SecurityException) {
            // Access was taken away while we were running.
        }
        return calls
    }

    /**
     * Best guess for the call a recording belongs to.
     * 1. If the file says when it was recorded, take the call that was running then.
     * 2. Otherwise take the call whose length is closest to the recording's
     *    (a recording can't be longer than its call). Newest wins a tie.
     */
    fun bestMatch(calls: List<CallEntry>, audioMs: Long, recordedAtMs: Long?): CallEntry? {
        if (recordedAtMs != null) {
            val running = calls.firstOrNull { c ->
                val end = c.startMs + c.durationSec * 1000
                recordedAtMs >= c.startMs - SLACK_MS && recordedAtMs <= end + SLACK_MS
            }
            if (running != null) return running
        }
        if (audioMs <= 0) return calls.firstOrNull()
        val audioSec = audioMs / 1000.0
        return calls
            .filter { audioSec <= it.durationSec + 3 }
            .minWithOrNull(
                compareBy<CallEntry> { abs(it.durationSec - audioSec) }
                    .thenByDescending { it.startMs }
            )
    }
}
