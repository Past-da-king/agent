package com.past9.phoneaos.voice

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Other sound (a video, music) DIPS while the agent is speaking and comes straight back when it stops. Nothing is
 * paused, the phone is never put in communication mode and no Bluetooth call link is opened, so what he is playing
 * keeps its full quality (3 Dec 2026: YouTube went tinny during a Live call).
 */
class DuckFocus(private val port: Port) {
    interface Port {
        fun request(): Boolean
        fun abandon()
    }

    private var held = false

    @Synchronized fun speaking(on: Boolean) {
        if (on == held) return
        held = on
        runCatching { if (on) port.request() else port.abandon() }
    }

    fun release() = speaking(false)

    companion object {
        /** How the agent's voice is declared to Android: the assistant, on the media path. */
        fun attributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        fun android(am: AudioManager): DuckFocus = DuckFocus(object : Port {
            private var current: AudioFocusRequest? = null
            override fun request(): Boolean {
                val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes()).build()
                current = r
                return am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            override fun abandon() { current?.let { am.abandonAudioFocusRequest(it) }; current = null }
        })
    }
}
