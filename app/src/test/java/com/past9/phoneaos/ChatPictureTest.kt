package com.past9.phoneaos

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.ChatPicture
import com.past9.phoneaos.ui.rememberChatPicture
import com.past9.phoneaos.ui.sampleFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A screenshot in the chat is decoded off the UI thread, no bigger than the screen (ui/ChatPicture.kt). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatPictureTest {
    @get:Rule val rule = createComposeRule()
    private fun png(name: String, w: Int, h: Int) = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, name).apply {
        outputStream().use { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.path

    @Test fun thePictureLandsAndFollowsItsRow() {
        val a = png("a.png", 3000, 1500); val b = png("b.png", 400, 800)
        var path by mutableStateOf(a); var got: ChatPicture? = null; var first: ChatPicture? = null
        rule.setContent { got = rememberChatPicture(path, path); if (first == null) first = got }
        assertEquals("its room is known at once", 2f, first!!.aspect, 0.01f)
        rule.waitUntil(5_000) { got?.image != null }
        assertEquals("half size is still wider than the screen", 1500, got!!.image!!.width)
        rule.runOnUiThread { path = b }; rule.waitForIdle()
        rule.waitUntil(5_000) { got?.image?.width == 400 }
        rule.runOnUiThread { path = "/nope.png" }; rule.waitForIdle()
        assertNull(got!!.image); assertEquals(0f, got!!.aspect, 0f)
    }

    @Test fun neverSmallerThanTheScreen() {
        assertEquals(1, sampleFor(1440, 1080)); assertEquals(2, sampleFor(4000, 1080)); assertEquals(4, sampleFor(4320, 1080)); assertTrue(sampleFor(10, 1080) == 1)
    }
}
