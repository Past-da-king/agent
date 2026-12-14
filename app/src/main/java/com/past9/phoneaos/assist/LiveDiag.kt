package com.past9.phoneaos.assist

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Counters only: what a real call actually did, small enough to send from the phone, never media and never a secret.
 *
 * Ayanda, 5 Dec 2026: the faults he reports happen on a call, away from any cable, so the app keeps its own last 120
 * events (setup model, frames sent and their age, share start and stop, tool calls, answers kept or dropped, audio
 * bytes) and writes them to its own files when a call ends.
 */
object LiveDiag {

    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun note(event: String) {
        lines.addLast(clock.format(Date()) + " " + event.take(160))
        // Also in the system log, so a call can be checked over adb without him sending the notes.
        runCatching { android.util.Log.i("LiveDiag", event.take(160)) }
        while (lines.size > 120) lines.removeFirst()
    }

    @Synchronized
    fun summary(): String = lines.joinToString("\n")

    /** Writes the last events to the app's own files and answers the file, so he can send it from the app. */
    fun write(context: Context): File? = runCatching {
        val file = File(context.filesDir, "live-diag.txt")
        file.writeText(summary() + "\n")
        file
    }.getOrNull()
}
