package com.past9.phoneaos.agent

import java.io.InputStream

/**
 * Where a crash in native code was, out of the report Android keeps of it (a protobuf "tombstone", Android 12 and later;
 * AOSP system/core/debuggerd/proto/tombstone.proto). On 27 and 30 Dec 2026 the app closed twice this way and the log
 * could only say "status 6", which names no culprit.
 *
 * Code lines only, as everywhere in this log: Android's own words about an abort can quote a text that was being handled,
 * so they are turned into one of [CAUSES] and never kept.
 */
object NativeStop {
    private const val FRAMES = 24
    private const val LARGEST = 32 * 1024 * 1024

    val CAUSES = listOf(
        "native memory ran out", "native memory was damaged", "a file was closed twice", "a wrong call into Java",
        "an error nothing caught in native code", "a library call refused what it was given", "the screen drawing gave up", "no reason given", "another reason")

    internal fun cause(said: String): String {
        fun has(vararg words: String) = words.any { it in said }
        return when {
            said.isBlank() -> CAUSES[7]
            has("out of memory", "OutOfMemory", "bad_alloc", "internal map failure", "Could not allocate", "ailed to allocate", "Cannot allocate memory", "Out of memory") -> CAUSES[0]
            has("Scudo ERROR", "heap corruption", "stack corruption") -> CAUSES[1]
            has("fdsan") -> CAUSES[2]
            has("JNI DETECTED ERROR", "JNI ERROR") -> CAUSES[3]
            has("terminating", "uncaught exception") -> CAUSES[4]
            has("FORTIFY") -> CAUSES[5]
            has("EGL", "GL ", "Vulkan", "vk", "RenderThread", "hwui", "GraphicBuffer") -> CAUSES[6]
            else -> CAUSES[8]
        }
    }

    /** "native: ..." lines: what the thread that stopped was doing. Empty when the report is not one. */
    fun lines(report: InputStream): List<String> = runCatching {
        val all = report.use { val b = it.readNBytesUpTo(LARGEST); b }
        var tid = 0L; var signal = ""; var said = ""
        val threads = HashMap<Long, Proto>()
        Proto(all, 0, all.size).each { field, number, part ->
            when (field) {
                6 -> tid = number
                10 -> part?.each { f, _, p -> if (f == 2) signal = p?.text().orEmpty() }
                14 -> said = part?.text().orEmpty()
                16 -> { var id = 0L; var of: Proto? = null
                    part?.each { f, n, p -> if (f == 1) id = n else if (f == 2) of = p }
                    of?.let { threads[id] = it } }
            }
        }
        val thread = threads[tid] ?: return emptyList()
        var name = ""
        val frames = ArrayList<String>()
        thread.each { f, _, p ->
            if (f == 2) name = p?.text().orEmpty()
            if (f == 4 && p != null && frames.size < FRAMES) {
                var pc = 0L; var function = ""; var offset = 0L; var file = ""
                p.each { g, n, q -> when (g) { 1 -> pc = n; 4 -> function = q?.text().orEmpty(); 5 -> offset = n; 6 -> file = q?.text().orEmpty() } }
                frames += "native: #%02d pc %016x %s".format(java.util.Locale.ROOT, frames.size, pc, file.substringAfterLast('/').substringAfterLast('!').replace(Regex("\\s"), "_").ifBlank { "unknown" }) +
                    if (function.isBlank()) "" else " (${function.replace('\n', ' ').take(160)}+$offset)"
            }
        }
        listOf("native: thread ${name.replace(Regex("[^\\w .\\-]"), "-").take(32).ifBlank { "unnamed" }}, ${signal.filter { it.isLetterOrDigit() }.ifBlank { "SIG" }}, ${cause(said)}") + frames
    }.getOrDefault(emptyList())

    private val HEAD = Regex("""native: thread [\w .\-]{1,32}, [A-Z0-9]{3,12}, ([a-z ]+)""")
    /** Is this the first line of [lines]? Only with one of [CAUSES]: nothing else gets out of the log. */
    fun isHead(line: String): Boolean = HEAD.matchEntire(line)?.let { it.groupValues[1] in CAUSES } == true

    private fun InputStream.readNBytesUpTo(most: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
        while (out.size() < most) { val n = read(b); if (n < 0) break; out.write(b, 0, n) }
        return out.toByteArray()
    }

    /** Just enough of protobuf's wire format to walk a message: every field with its number or its bytes. */
    private class Proto(val b: ByteArray, val from: Int, val to: Int) {
        fun text() = String(b, from, to - from, Charsets.UTF_8)
        fun each(take: (field: Int, number: Long, part: Proto?) -> Unit) {
            var i = from
            fun varint(): Long { var v = 0L; var s = 0
                while (true) { check(i < to && s < 64); val c = b[i++].toInt(); v = v or ((c and 0x7f).toLong() shl s); if (c and 0x80 == 0) return v; s += 7 } }
            while (i < to) {
                val key = varint(); val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> take(field, varint(), null)
                    1 -> { check(i + 8 <= to); i += 8 }
                    2 -> { val n = varint(); check(n >= 0 && n <= to - i); val at = i; i += n.toInt(); take(field, 0, Proto(b, at, i)) }
                    5 -> { check(i + 4 <= to); i += 4 }
                    else -> error("not a report")
                }
            }
        }
    }
}
