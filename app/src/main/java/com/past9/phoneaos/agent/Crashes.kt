package com.past9.phoneaos.agent

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** A small log of what went wrong in the background, so one failure is recorded and never takes the app down. */
object Crashes {
    private const val MAX = 64_000

    fun record(context: Context, what: String, t: Throwable? = null) {
        runCatching {
            android.util.Log.e("AgentCrash", what, t)
            val f = File(context.filesDir, "crashes.log")
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2))
            f.appendText("${java.time.ZonedDateTime.now()} $what\n${t?.stackTraceToString()?.lineSequence()?.take(12)?.joinToString("\n").orEmpty()}\n\n")
        }
    }

    // ---- why the app closed ----

    /** In the app's own shared folder (Android/data/<app>/files), so a linked computer can read it (phone_files). */
    const val LOG = "why-it-closed.txt"
    private const val SEEN = "why_it_closed_seen"

    /**
     * What failed and where, never what was said: class names and code lines only. An exception's own message can hold
     * words of a chat, so it is left out.
     */
    fun frames(t: Throwable): String = buildString {
        var at: Throwable? = t
        var depth = 0
        while (at != null && depth < 4) {
            appendLine((if (depth == 0) "" else "caused by ") + at::class.java.name)
            at.stackTrace.take(if (depth == 0) 24 else 12).forEach { appendLine("  at $it") }
            at = at.cause?.takeIf { c -> c !== at }
            depth++
        }
    }

    /** The UI thread's code lines out of the system's trace of a frozen app. */
    fun mainFrames(trace: Sequence<String>): List<String> = trace.dropWhile { !it.startsWith("\"main\"") }.drop(1).takeWhile { it.isNotBlank() }
        .map { it.trim() }.filter { it.startsWith("at ") || it.startsWith("native:") }.take(40).toList()

    /** A failure that is about to close the app. */
    fun closing(context: Context, thread: Thread, t: Throwable) {
        val rt = Runtime.getRuntime()
        write(context, "crash on ${if (thread === android.os.Looper.getMainLooper()?.thread) "the UI thread" else "a background thread"}, memory ${(rt.totalMemory() - rt.freeMemory()) shr 20} of ${rt.maxMemory() shr 20} MB\n${frames(t)}")
    }

    /** At start: what Android says about the times the app closed since last time (frozen, crashed, out of memory, killed). */
    fun noteExits(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val prefs = context.getSharedPreferences("why_it_closed", Context.MODE_PRIVATE)
            val seen = prefs.getLong(SEEN, 0L)
            val exits = context.getSystemService(android.app.ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 20)
                .filter { it.timestamp > seen && it.processName == context.packageName }.sortedBy { it.timestamp }
            val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            exits.forEach { e ->
                val lines = if (e.reason == android.app.ApplicationExitInfo.REASON_ANR) runCatching { e.traceInputStream?.bufferedReader()?.useLines { mainFrames(it) } }.getOrNull().orEmpty() else emptyList()
                write(context, "closed${if (e.timestamp < updated) " (the version before this one)" else ""}: ${reason(e.reason)}, ${if (e.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) "on screen" else "in the background"}, memory ${e.pss / 1024} MB, status ${e.status}\n" +
                    lines.joinToString("") { "  $it\n" }, e.timestamp)
            }
            exits.lastOrNull()?.let { prefs.edit().putLong(SEEN, it.timestamp).apply() }
        }
    }

    private fun reason(code: Int) = when (code) {
        android.app.ApplicationExitInfo.REASON_ANR -> "froze (ANR)"
        android.app.ApplicationExitInfo.REASON_CRASH -> "crashed"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed in native code"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone ran out of memory"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed by the system"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "closed or updated by the person"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "stopped by the person"
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
        else -> "reason $code"
    }

    private val CLOSED = Regex("""\d{4}-\d\d-\d\dT[\d:.]+ [\w.\-]+ closed(?: \(the version before this one\))?: ([\w ()]+), (?:on screen|in the background), memory \d+ MB, status -?\d+""")
    private val CRASH = Regex("""\d{4}-\d\d-\d\dT[\d:.]+ [\w.\-]+ crash on (?:the UI|a background) thread, memory \d+ of \d+ MB""")
    private val REASONS by lazy { (0..40).map { reason(it) }.toSet() }
    private fun isHead(line: String) = CRASH.matches(line) || CLOSED.matchEntire(line)?.let { it.groupValues[1] in REASONS } == true
    private val CODE = listOf(
        Regex("""(caused by )?[\w$]+(\.[\w$\-]+)+"""),
        Regex("""at [\w$.<>\-/@]+\([\w$.<>\-]*( [mM]ethod| Source)?(:-?\d+)?\)"""),
        Regex("""native: #\d+ pc [0-9a-f]+ +\S+( \(.*\))?"""))

    /** The log as separate closings, oldest first. Only the kinds of line this file writes come out: anything else stays. */
    @Synchronized fun read(context: Context): List<String> {
        val f = File(context.getExternalFilesDir(null) ?: return emptyList(), LOG)
        if (!f.isFile) return emptyList()
        val out = ArrayList<StringBuilder>()
        f.forEachLine { raw ->
            val line = raw.trim()
            if (isHead(line)) out += StringBuilder(line)
            else if (CODE.any { it.matches(line) }) out.lastOrNull()?.append("\n  ")?.append(line)
        }
        return out.map { it.toString() }
    }

    @Synchronized private fun write(context: Context, what: String, at: Long = System.currentTimeMillis()) {
        runCatching {
            val f = File(context.getExternalFilesDir(null) ?: return, LOG)
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2))
            f.appendText("${Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDateTime()} ${com.past9.phoneaos.BuildConfig.VERSION_NAME} $what\n")
        }
    }
}
