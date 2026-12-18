package com.past9.phoneaos.remote

import android.content.Context
import com.past9.phoneaos.App
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A file the phone fetches itself, for receive_file with a url (18 Dec 2026).
 *
 * A helper could only push a file in base64 chunks through its own tool calls, and those are cut at about 12 KB, so a
 * 50 MB APK never reached the phone. Now the helper names where the file is and the phone downloads it in the
 * background: an https address with no pass sent (never the link's pass to a stranger), or a path on the computer the
 * phone is linked to (/v1/file, with the pass, through the pinned link). A dropped network is retried with a growing
 * wait for up to an hour, resuming with a Range request where the server allows it, so a rural signal that comes and
 * goes still ends with the file. The call answers at once; the same transferId again reads how far it got.
 */
object UrlReceives {
    data class State(val status: String, val bytes: Long, val total: Long, val name: String, val path: String? = null, val error: String? = null) {
        fun json(): String = JSONObject().put("status", status).put("bytes", bytes).put("name", name)
            .apply { if (total > 0) put("size", total); path?.let { put("path", it) }; error?.let { put("error", it) } }.toString()
    }

    private val states = ConcurrentHashMap<String, State>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private const val GIVE_UP_MS = 60L * 60_000L

    fun known(id: String): Boolean = states.containsKey(id)

    /** Is this address on the computer this phone is linked to (a path, or a /v1/ link of its own)? */
    internal fun isLinkedPath(url: String): Boolean = !url.startsWith("https://") && !url.startsWith("http://")

    /** The file's name from the address when none was given. */
    internal fun nameFrom(url: String): String {
        val tail = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').substringAfterLast('\\')
        val decoded = runCatching { java.net.URLDecoder.decode(tail, "UTF-8") }.getOrDefault(tail)
        return decoded.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }.take(120)
    }

    suspend fun start(context: Context, id: String, url: String, name: String?, sha256: String?, save: (String, File) -> String, card: suspend (String, File?) -> Unit): String {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return "Invalid transferId"
        states[id]?.let { s -> if (s.status != "failed" || url.isBlank()) return s.json() }
        if (url.isBlank()) return "Give url: the address to fetch the file from."
        if (url.startsWith("http://")) return "Use an https:// address (or a path on the linked computer)."
        if (sha256 != null && !sha256.matches(Regex("[0-9a-fA-F]{64}"))) return "sha256 must be 64 hex characters."
        val fileName = (name ?: nameFrom(url)).substringAfterLast('/').substringAfterLast('\\').ifBlank { "file" }
        states[id] = State("downloading", 0, 0, fileName)
        val app = context.applicationContext
        jobs[id] = App.graph(app).scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val part = File(app.cacheDir, "received-transfers/$id.dl").apply { parentFile?.mkdirs() }
            val deadline = System.currentTimeMillis() + GIVE_UP_MS
            var wait = 2_000L
            var lastError = ""
            while (isActive && System.currentTimeMillis() < deadline) {
                try {
                    fetch(url, part) { bytes, total -> states[id] = State("downloading", bytes, total, fileName) }
                    // Whole: check it against the sha256 he gave, then keep it exactly as a chunked file is kept.
                    if (sha256 != null) {
                        val actual = sha256Of(part)
                        if (!actual.equals(sha256, ignoreCase = true)) {
                            part.delete()
                            states[id] = State("hash_mismatch", 0, 0, fileName, error = "sha256 was $actual")
                            return@launch
                        }
                    }
                    // save() keeps the chat's copy (FileCards.copy) and puts it in Downloads, as for a chunked file.
                    val path = save(fileName, part)
                    val size = part.length()
                    part.delete()
                    states[id] = State("received", size, size, fileName, path)
                    card(fileName, null)
                    return@launch
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) {
                    lastError = e.message.orEmpty().ifBlank { e.javaClass.simpleName }
                    android.util.Log.w("ReceiveUrl", "transfer ${id.take(12)}: $lastError, retrying in ${wait / 1000}s")
                    val prev = states[id]
                    states[id] = State("downloading", part.length(), prev?.total ?: 0, fileName, error = "retrying: $lastError")
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(60_000L)
                }
            }
            states[id] = State("failed", part.length(), states[id]?.total ?: 0, fileName, error = lastError.ifBlank { "gave up after an hour" })
        }
        return states[id]!!.json()
    }

    /** Download into [part], resuming from its length when the server answers 206. */
    private fun fetch(url: String, part: File, progress: (Long, Long) -> Unit) {
        if (isLinkedPath(url)) {
            val s = RemoteHub.session.value ?: throw java.io.IOException("The phone isn't linked to a computer right now")
            val (api, base) = s.downloader() ?: throw java.io.IOException("No computer is answering right now")
            // The computer's own file route: whole file each time (it is on the same link as the chat).
            part.delete()
            api.download(base, url, s.pass) { input, _ -> copy(input, FileOutputStream(part), 0, -1, progress) }
            return
        }
        val have = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        plain.newCall(req).execute().use { r ->
            val body = r.body ?: throw java.io.IOException("Empty answer")
            when {
                r.code == 206 && have > 0 -> {
                    val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    copy(body.byteStream(), FileOutputStream(part, true), have, total, progress)
                }
                r.code == 416 && have > 0 -> return // already whole
                r.isSuccessful -> copy(body.byteStream(), FileOutputStream(part, false), 0, body.contentLength(), progress)
                else -> throw java.io.IOException("The server answered ${r.code}")
            }
        }
    }

    private fun copy(input: java.io.InputStream, out: FileOutputStream, start: Long, total: Long, progress: (Long, Long) -> Unit) {
        out.use { o ->
            input.use { i ->
                val buf = ByteArray(64 * 1024)
                var done = start
                var lastShown = 0L
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    if (done - lastShown > 256 * 1024) { progress(done, total); lastShown = done }
                }
                progress(done, total)
                if (total > 0 && done < total) throw java.io.IOException("Cut off at $done of $total bytes")
            }
        }
    }

    private fun sha256Of(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** For https addresses that are not the linked computer: no pass, normal certificate checks. */
    private val plain: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }

    internal fun clearForTest() { jobs.values.forEach { it.cancel() }; jobs.clear(); states.clear() }
}
