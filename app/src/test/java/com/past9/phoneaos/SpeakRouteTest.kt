package com.past9.phoneaos

import com.past9.phoneaos.voice.SpeakRoute
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix 4: "Speak even when earphones are not connected".
 *
 * On means the reader always speaks (how it behaved before the switch). Off means it only speaks when the sound is
 * going somewhere private: earphones, a headset, a hearing aid, a private Bluetooth route, or the phone at his ear.
 * The rule is one pure function so both ways are proven without a phone.
 */
class SpeakRouteTest {
    @Test fun onAlwaysSpeaks() {
        assertTrue(SpeakRoute.allowed(speakWithoutEarphones = true, privateRoute = false))
        assertTrue(SpeakRoute.allowed(speakWithoutEarphones = true, privateRoute = true))
    }

    @Test fun offSpeaksOnlyIntoAPrivateRoute() {
        assertFalse(SpeakRoute.allowed(speakWithoutEarphones = false, privateRoute = false))
        assertTrue(SpeakRoute.allowed(speakWithoutEarphones = false, privateRoute = true))
    }
}
