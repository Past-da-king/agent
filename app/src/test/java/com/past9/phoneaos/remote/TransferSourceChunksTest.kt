package com.past9.phoneaos.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The pull half on the phone (11 Dec 2026): chunks out of a real file, byte-identical, resumable by index. */
class TransferSourceChunksTest {
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tempFile(bytes: ByteArray): File {
        val file = File.createTempFile("serve", ".bin")
        file.writeBytes(bytes)
        file.deleteOnExit()
        return file
    }

    @Test
    fun `index 0 carries the whole file's facts and its first chunk`() {
        TransferSourceChunks.clear()
        val bytes = ByteArray(600 * 1024) { (it * 7 % 251).toByte() }
        val file = tempFile(bytes)
        val first = TransferSourceChunks.read(file, 0)
        assertEquals(false, first.end)
        // One chunk now, because 1 MiB is under the 600 KB file's size: the chunk size is the transfer's own.
        assertEquals(1, first.meta.total)
        assertEquals(bytes.size.toLong(), first.meta.size)
        assertEquals(sha(bytes), first.meta.sha256)
        // The whole 600 KB file is one 1 MiB chunk now, so the first answer carries all of it.
        assertEquals(bytes.size, first.bytes.size)
        assertTrue(first.bytes.contentEquals(bytes))
    }

    @Test
    fun `every chunk in order rebuilds the file byte for byte`() {
        TransferSourceChunks.clear()
        val bytes = ByteArray(700 * 1024 + 17) { (it * 13 % 251).toByte() }
        val file = tempFile(bytes)
        val total = TransferSourceChunks.read(file, 0).meta.total
        val out = java.io.ByteArrayOutputStream()
        for (index in 0 until total) out.write(TransferSourceChunks.read(file, index).bytes)
        assertTrue(out.toByteArray().contentEquals(bytes))
        assertEquals(sha(bytes), sha(out.toByteArray()))
    }

    @Test
    fun `an index past the end says end rather than inventing bytes`() {
        TransferSourceChunks.clear()
        val file = tempFile(ByteArray(10) { 1 })
        val end = TransferSourceChunks.read(file, 5)
        assertTrue(end.end)
        assertEquals(0, end.bytes.size)
        assertEquals(sha(ByteArray(10) { 1 }), end.meta.sha256)
    }

    @Test
    fun `a file that changes between reads gets a new sha`() {
        TransferSourceChunks.clear()
        val file = tempFile(ByteArray(1024) { 2 })
        val before = TransferSourceChunks.read(file, 0).meta.sha256
        Thread.sleep(5)
        file.writeBytes(ByteArray(1024) { 3 })
        file.setLastModified(file.lastModified() + 1000)
        val after = TransferSourceChunks.read(file, 0).meta.sha256
        assertTrue(before != after)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a folder cannot be served`() {
        TransferSourceChunks.clear()
        val dir = File.createTempFile("serve-dir", "").apply { delete(); mkdirs(); deleteOnExit() }
        TransferSourceChunks.read(dir, 0)
    }
}
