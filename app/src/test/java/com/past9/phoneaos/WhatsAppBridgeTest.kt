package com.past9.phoneaos

import com.past9.phoneaos.system.WhatsAppMessage
import org.junit.Assert.*
import org.junit.Test

class WhatsAppBridgeTest {
    @Test fun keyAndTextDetermineDuplicate() {
        val message = WhatsAppMessage("notification", "Sam", "Family", "Hello", 10L, true)
        assertEquals(message.fingerprint, message.copy(time = 20L).fingerprint)
        assertNotEquals(message.fingerprint, message.copy(key = "different").fingerprint)
        assertNotEquals(message.fingerprint, message.copy(text = "Hi").fingerprint)
    }

    @Test fun normalizesMediaWithoutCopyingAttachments() {
        assertEquals("[voice note]", WhatsAppMessage.preview("🎤 Voice message (0:14)", null))
        assertEquals("[voice note]", WhatsAppMessage.preview("", "audio/ogg"))
        assertEquals("[photo]", WhatsAppMessage.preview("📷 Caption", null))
        assertEquals("[photo]", WhatsAppMessage.preview("", "image/jpeg"))
        assertEquals("Can you send a photo?", WhatsAppMessage.preview("Can you send a photo?", null))
    }
}
