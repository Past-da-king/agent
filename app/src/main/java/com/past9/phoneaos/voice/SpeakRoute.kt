package com.past9.phoneaos.voice

/**
 * When the voice reader may read a reply out loud.
 *
 * 11 Dec 2026 (Ayanda): "Voice reader: add a setting 'Speak even when earphones are not connected' and respect it -
 * today it reads replies aloud regardless." Off means it speaks only where nobody else can hear it: earphones, a
 * headset, a hearing aid, a private Bluetooth route or the phone held to the ear. On (the default, how it behaved
 * before the switch existed) means it always speaks.
 *
 * Pure, so the rule is proven both ways without a phone.
 */
object SpeakRoute {
    fun allowed(speakWithoutEarphones: Boolean, privateRoute: Boolean): Boolean = speakWithoutEarphones || privateRoute
}
