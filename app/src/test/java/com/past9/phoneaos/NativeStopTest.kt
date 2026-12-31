package com.past9.phoneaos

import com.past9.phoneaos.agent.Crashes
import com.past9.phoneaos.agent.NativeStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Where a crash in native code was (agent/NativeStop.kt), read out of the report Android keeps of it. */
class NativeStopTest {
    private class Msg { val out = ByteArrayOutputStream()
        fun v(n: Long) { var x = n; while (x and 0x7fL.inv() != 0L) { out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun num(f: Int, n: Long) = apply { v((f shl 3).toLong()); v(n) }
        fun part(f: Int, b: ByteArray) = apply { v(((f shl 3) or 2).toLong()); v(b.size.toLong()); out.write(b) }
        fun part(f: Int, s: String) = part(f, s.toByteArray())
        fun part(f: Int, m: Msg) = part(f, m.out.toByteArray()) }

    private fun report(said: String): ByteArray {
        fun frame(pc: Long, file: String, fn: String) = Msg().num(1, pc).num(2, -1L).part(4, fn).num(5, 164).part(6, file)
        fun thread(id: Long, name: String, vararg f: Msg) = Msg().num(1, id).part(2, Msg().num(1, id).part(2, name).also { t -> f.forEach { t.part(4, it) } })
        return Msg().num(1, 1).part(2, "a/phone").num(5, 900).num(6, 931).part(10, Msg().num(1, 6).part(2, "SIGABRT")).part(14, said)
            .part(16, thread(900, "main", frame(1, "/system/lib64/libart.so", "wrong thread")))
            .part(16, thread(931, "RenderThread", frame(0x5a3b4, "/apex/com.android.runtime/lib64/bionic/libc.so", "abort"), frame(0x1c, "/data/app/~~x==/com.a/base.apk!libdraws.so", "")))
            .out.toByteArray()
    }

    @Test fun itNamesTheThreadTheCauseAndTheCode() {
        assertEquals(listOf(
            "native: thread RenderThread, SIGABRT, a file was closed twice",
            "native: #00 pc 000000000005a3b4 libc.so (abort+164)",
            "native: #01 pc 000000000000001c libdraws.so"),
            NativeStop.lines(ByteArrayInputStream(report("fdsan: attempted to close file descriptor 88"))))
    }

    @Test fun whatWasBeingHandledIsNeverKept() {
        val out = NativeStop.lines(ByteArrayInputStream(report("JNI DETECTED ERROR IN APPLICATION: input is not valid Modified UTF-8 string: 'Mum said she is on her way'")))
        assertFalse("$out", out.any { "Mum" in it })
        assertTrue("$out", out.first().endsWith("a wrong call into Java"))
    }

    @Test fun somethingThatIsNotAReportGivesNothing() {
        assertEquals(emptyList<String>(), NativeStop.lines(ByteArrayInputStream("\"main\" prio=5\n at a.b".toByteArray())))
        assertEquals(emptyList<String>(), NativeStop.lines(ByteArrayInputStream(ByteArray(0))))
        val cut = report("fdsan").let { it.copyOf(it.size - 20) }
        assertEquals(emptyList<String>(), NativeStop.lines(ByteArrayInputStream(cut)))
    }

    @Test fun aClosingIsPutDownToTheVersionItHappenedIn() {
        val v = "1000 0.15.146\n5000 0.15.147"
        assertEquals("before-0.15.146", Crashes.versionAt(v, 900))
        assertEquals("0.15.146", Crashes.versionAt(v, 4999))
        assertEquals("0.15.147", Crashes.versionAt(v, 5000))
    }
}
