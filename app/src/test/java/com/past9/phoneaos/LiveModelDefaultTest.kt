package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveAssistant
import com.past9.phoneaos.browser.CallBridge
import com.past9.phoneaos.voice.LiveModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Live conversation model is asked for in ONE place (voice/LiveModels.kt) and every default uses it.
 *
 * gemini-4-live is the model his Google key reaches: checked against GET /v1beta/models on 3 Dec 2026
 * (displayName "Gemini 4 Live", supports bidiGenerateContent), and a real session on it answered audio with
 * a tool call. A linked computer's one-use token still names the model and always wins over this default.
 */
class LiveModelDefaultTest {

    @Test fun theLiveModelIsGemini4LiveEverywhereItIsDefaulted() {
        assertEquals("gemini-4-live", LiveModels.DEFAULT)
        // the constants the app really uses: the assistant and the browser call read the one place
        assertEquals(LiveModels.DEFAULT, LiveAssistant.DEFAULT_MODEL)
        assertEquals(LiveModels.DEFAULT, CallBridge.DEFAULT_MODEL)
        // never a translate, transcribe or extended-thinking variant: they exist on the key but are not the call
        assertFalse(LiveModels.ORDER.any { it.contains("translate") || it.contains("transcribe") || it.contains("extended-thinking") })
        assertEquals("gemini-4-live", LiveModels.ORDER.first())
    }

    @Test fun theModelsAfterItAreOnlyTheOnesStillServed() {
        assertEquals("gemini-3.8-live", LiveModels.after("gemini-4-live"))
        // a token names the model "models/gemini-4-live": the same model
        assertEquals("gemini-4-live", LiveModels.bare("models/gemini-4-live"))
        assertEquals("gemini-3.8-live", LiveModels.after("models/gemini-4-live"))
        assertEquals("gemini-3.1-flash-live-preview", LiveModels.after("gemini-3.8-live"))
        assertNull("nothing after the oldest model", LiveModels.after("gemini-3.1-flash-live-preview"))
    }

    @Test fun whatCountsAsAModelThatIsNotThere() {
        val google = "models/gemini-4-live is not found for API version v1beta, or is not supported for bidiGenerateContent."
        assertTrue(LiveModels.unavailable(1007, google))
        // never a key, a quota or a dead line: those must not change the model
        assertFalse(LiveModels.unavailable(1007, "API key not valid. Please pass a valid API key."))
        assertFalse(LiveModels.unavailable(1007, "Quota exceeded for model requests"))
        assertFalse(LiveModels.unavailable(1011, "socket failed: failed to connect to generativelanguage.googleapis.com"))
        assertFalse(LiveModels.unavailable(null, ""))
    }
}
