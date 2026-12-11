package com.past9.phoneaos.remote

import java.io.File
import java.security.MessageDigest
import java.util.Properties

data class ReceiveResult(val status: String, val bytes: Long, val path: String? = null, val nextIndex: Int? = null, val name: String? = null)

/**
 * One durable transfer per id, and it takes its chunks **in any order** (11 Dec 2026).
 *
 * Until 0.15.120 a chunk whose index was not exactly the next one was dropped, so a computer that sent several at
 * once (a wave, devices/transfer-engine.ts) had most of its chunks refused and the file crawled through the relay hop
 * to this phone. Now every chunk is kept under its own index and the file is assembled the moment the last one lands;
 * `nextIndex` is still the first index the phone does not hold, so a sender that expects the old answer sees exactly
 * what it always saw.
 */
class ReceiveFileStore(private val root: File, private val save: (String, File) -> String) {
    companion object {
        private val lock = Any()
        /** A chunk more than this far past the next one is refused: a sender never needs a window wider than this. */
        private const val MAX_AHEAD = 4096
    }

    fun accept(id: String, index: Int, total: Int?, data: ByteArray, name: String?, size: Long?, sha256: String?): ReceiveResult = synchronized(lock) {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid transferId" }
        require(index >= 0 && data.size <= 1024 * 1024) { "Invalid chunk" }
        root.mkdirs()
        val meta = File(root, "$id.properties")
        val held = File(root, id)
        val p = Properties()
        if (meta.exists()) meta.inputStream().use { p.load(it) }
        else {
            require(index == 0 && total != null && total in 1..100000 && size != null && size >= 0 && sha256 != null && sha256.matches(Regex("[0-9a-fA-F]{64}"))) { "First chunk needs total, size and sha256" }
            val safeName = name?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: error("First chunk needs a name")
            p.setProperty("name", safeName)
            p.setProperty("total", total.toString())
            p.setProperty("size", size.toString())
            p.setProperty("sha256", sha256.lowercase())
            p.setProperty("next", "0")
            p.setProperty("bytes", "0")
            meta.outputStream().use { p.store(it, null) }
        }
        if (p.getProperty("status") == "received") return@synchronized ReceiveResult("received", p.getProperty("bytes").toLong(), p.getProperty("path"))
        if (index == 0 && (name != p.getProperty("name") || size != p.getProperty("size").toLong() || sha256?.lowercase() != p.getProperty("sha256") || total != p.getProperty("total").toInt())) error("Transfer metadata does not match")
        val chunks = p.getProperty("total").toInt()
        require(index < chunks) { "Invalid chunk index" }
        val next = p.getProperty("next").toInt()
        require(index < next + MAX_AHEAD) { "That chunk is too far ahead" }
        held.mkdirs()
        val part = File(held, "$index.part")
        if (!part.exists()) {
            part.writeBytes(data)
            // A repeat of a chunk already held changes nothing and answers from what this phone has.
        }
        val bytes = held.listFiles()?.sumOf { it.length() } ?: 0L
        var firstMissing = next
        while (File(held, "$firstMissing.part").exists()) firstMissing += 1
        if (firstMissing < chunks) {
            p.setProperty("next", firstMissing.toString())
            p.setProperty("bytes", bytes.toString())
            meta.outputStream().use { p.store(it, null) }
            return@synchronized ReceiveResult("partial", bytes, nextIndex = firstMissing)
        }
        // Every chunk is here: put them in order, check the whole file against its sha256, and only then save it.
        val whole = File(root, "$id.whole")
        whole.outputStream().use { out ->
            for (at in 0 until chunks) File(held, "$at.part").inputStream().use { it.copyTo(out) }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        whole.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (bytes != p.getProperty("size").toLong() || actual != p.getProperty("sha256")) {
            meta.delete(); whole.delete(); held.deleteRecursively()
            return@synchronized ReceiveResult("hash_mismatch", bytes)
        }
        val kept = p.getProperty("name")
        val path = save(kept, whole)
        p.setProperty("status", "received")
        p.setProperty("bytes", bytes.toString())
        p.setProperty("path", path)
        meta.outputStream().use { p.store(it, null) }
        whole.delete()
        held.deleteRecursively()
        ReceiveResult("received", bytes, path, name = kept)
    }
}
