package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.remote.DeviceTools
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * phone_crash_log: why the app closed, for a linked computer. Android keeps the app's shared folder private, so
 * phone_file_get could not read it on his phone (31 Dec 2026).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashLogToolTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val log get() = File(ctx.getExternalFilesDir(null), "why-it-closed.txt")
    @Before fun setUp() { log.delete() }

    private fun read(args: JSONObject = JSONObject()): String = runBlocking {
        val (ok, out) = DeviceTools.run(ctx, "phone_crash_log", args, 10_000)
        assertTrue("$out", ok); out as String
    }

    @Test fun aLinkedComputerIsOfferedItAsReadOnly() {
        assertTrue("phone_crash_log" in DeviceTools.LENT)
        val cat = DeviceTools.catalogue(ctx)
        val t = (0 until cat.length()).map { cat.getJSONObject(it) }.firstOrNull { it.getString("name") == "phone_crash_log" }
        assertTrue("not in what the phone offers", t != null)
        assertTrue(t!!.getBoolean("readOnly"))
        assertEquals("the app's raw log lines stay off until he switches them on", false, DeviceTools.GROUPS["logs"])
    }

    @Test fun itReturnsTheLogAndLeavesItAlone() {
        val text = "2026-12-30T20:36:43.015 0.15.141 closed (the version before this one): froze (ANR), on screen, memory 0 MB, status 0\n" +
            "  at org.json.JSONTokener.nextValue(JSONTokener.java:1)\n  at com.past9.phoneaos.ui.MainThread.meta(MainThread.kt:95)\n" +
            "2026-12-30T20:40:00 0.15.141 crash on the UI thread, memory 20 of 256 MB\njava.lang.IllegalStateException\n  at com.past9.phoneaos.X.y(X.kt:2)\ncaused by java.io.IOException\n"
        log.writeText(text)
        val out = read()
        text.lines().filter { it.isNotBlank() }.forEach { assertTrue("missing: $it\nin $out", out.contains(it.trim())) }
        assertTrue(out.contains(BuildConfig.VERSION_NAME))
        assertEquals(text, log.readText())
    }

    @Test fun whereANativeCrashWasIsPassedOn() {
        log.writeText("2026-12-30T21:35:26 before-0.15.147 closed: crashed in native code, on screen, memory 210 MB, status 6\n" +
            "  native: thread RenderThread, SIGABRT, the screen drawing gave up\n  native: #00 pc 000000000005a3b4 libc.so (abort+164)\n  native: thread RenderThread, SIGABRT, Mum said so\n")
        val out = read()
        assertTrue(out, out.contains("before-0.15.147 closed: crashed in native code") && out.contains("the screen drawing gave up") && out.contains("libc.so (abort+164)"))
        assertFalse(out, out.contains("Mum"))
    }

    @Test fun aLineThatIsNotACodeLineNeverLeavesThePhone() {
        log.writeText("2026-12-30T20:36:43 0.15.141 closed: crashed, on screen, memory 0 MB, status 0\nMum said she is on her way\njava.lang.IllegalStateException: Mum said so\n  at a.b.C.d(C.kt:1)\n  at the shop with Mum\n")
        val out = read()
        assertFalse(out, out.contains("Mum"))
        assertTrue(out, out.contains("a.b.C.d(C.kt:1)"))
    }

    @Test fun withNothingWrittenItSaysSo() { assertTrue(read().contains("has not closed")) }
}
