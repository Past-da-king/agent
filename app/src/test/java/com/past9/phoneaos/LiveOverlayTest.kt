package com.past9.phoneaos

import com.past9.phoneaos.assist.Feed
import com.past9.phoneaos.assist.FeedJob
import com.past9.phoneaos.assist.FeedState
import com.past9.phoneaos.assist.LiveAssistCore
import com.past9.phoneaos.assist.LiveTools
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.remote.LiveCard
import com.past9.phoneaos.remote.LiveStep
import com.past9.phoneaos.voice.DuckFocus
import com.past9.phoneaos.voice.SpokenResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live on 3 Dec 2026: media dips only while it speaks, it has its own tools, the overlay shows the work, news is weighed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveOverlayTest {
    @Test fun otherSoundDipsOnlyWhileTheAgentSpeaks() {
        val log = ArrayList<String>()
        val d = DuckFocus(object : DuckFocus.Port {
            override fun request(): Boolean { log += "take"; return true }
            override fun abandon() { log += "give" }
        })
        assertEquals(emptyList<String>(), log)
        d.speaking(true); d.speaking(true); d.speaking(false); d.speaking(false); d.speaking(true); d.release()
        assertEquals(listOf("take", "give", "take", "give"), log)
    }

    @Test fun theVoiceIsMediaNotAPhoneCall() {
        assertEquals(android.media.AudioAttributes.USAGE_ASSISTANT, DuckFocus.attributes().usage)
    }

    @Test fun everyToolSitsInOneDeclarationsArrayAndLiveHasItsOwn() {
        val tools = LiveAssistCore.tools()
        assertEquals(1, tools.length())
        val d = tools.getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until d.length()).map { d.getJSONObject(it).getString("name") }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.containsAll(listOf("hand_to_agent", "look_at_screen", "phone_location", "read_notifications", "read_web_page", "open_on_phone", "installed_apps")))
    }

    @Test fun liveDrivesTheScreenFromTheSameDeclarationsArray() {
        val tools = LiveAssistCore.tools(screen = true)
        assertEquals(1, tools.length())
        val d = tools.getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until d.length()).map { d.getJSONObject(it).getString("name") }
        assertTrue(names.containsAll(com.past9.phoneaos.assist.LiveScreen.NAMES))
        assertTrue(LiveAssistCore.systemPrompt("A", "B", true, screen = true).contains("Never type a password"))
        java.io.File("build/live-setup-tools.json").also { it.parentFile?.mkdirs() }.writeText(org.json.JSONObject().put("tools", tools).put("system", LiveAssistCore.systemPrompt("Hina", "Ayanda", true, screen = true)).toString())
    }

    @Test fun threeFailedTriesInARowHandOver() {
        val s = com.past9.phoneaos.assist.LiveScreen.Strikes()
        assertEquals(false, s.note("a", false)); assertEquals(false, s.note("b", false)); assertEquals(false, s.note("c", true))
        assertEquals(false, s.note("d", false)); assertEquals(false, s.note("e", false)); assertEquals(true, s.note("f", false))
        assertTrue(s.summary().contains("f (failed)"))
        assertTrue(com.past9.phoneaos.assist.LiveScreen.failed("screen_tap", "There is no element [4] on the screen."))
        assertEquals(false, com.past9.phoneaos.assist.LiveScreen.failed("screen_tap", "Pressed Save.\n[1] button \"Done\" at 10,20"))
    }

    @Test fun whatWasPlayingIsKeptOnlyTheLastStretchAndHandedOverOnce() {
        val mix = com.past9.phoneaos.voice.PlaybackMix(8)
        mix.offer(byteArrayOf(1, 2, 3, 4, 5, 6), 6)
        mix.offer(byteArrayOf(7, 8, 9, 10), 4)
        assertEquals(listOf<Byte>(3, 4, 5, 6, 7, 8, 9, 10), mix.take().flatMap { it.toList() })
        assertTrue(mix.take().isEmpty())
        assertTrue(LiveAssistCore.LISTENING_ON.contains("silent"))
    }

    @Test fun openingNeedsALinkOrAnApp() {
        assertNull(LiveTools.openIntent(org.json.JSONObject()))
        assertEquals("android.intent.action.VIEW", LiveTools.openIntent(org.json.JSONObject().put("url", "https://x.test"))!!.getString("action"))
    }

    private fun row(id: Long, kind: String, text: String, meta: String = "{}") = ChatItem(id, kind, text, meta, id)

    private fun card(row: String, state: String, line: String, steps: List<LiveStep> = emptyList(), done: String = "") =
        LiveCard(row, row, "main", "Researcher", state, false, line, done, 0, "", "plain", "", "", "", "", "", 1L, 0L, "", "", steps)

    @Test fun theFeedShowsTheJobTheStepsTheHelpersAndTheResult() {
        val rows = listOf(row(1, "activity", "Old step"), row(5, "activity", "Searching the web", """{"status":"running"}"""), row(6, "user", "x", """{"call":true}"""))
        val cards = listOf(card("old", "done", "", done = "Yesterday"), card("new", "working", "Reading reviews", listOf(LiveStep("Opened a page", "done", 2))))
        val f = Feed.build(FeedJob("research this", true), rows, cards, 1, setOf("old"), true)
        assertEquals(listOf("Searching the web", "Opened a page", "Reading reviews"), f.items.map { it.text })
        assertEquals("Reading reviews", f.headline)
        assertTrue(f.working)
        val done = Feed.build(FeedJob("research this", true), rows + row(7, "agent", "**Three** options found."), emptyList(), 5, emptySet(), false)
        assertEquals("Three options found.", done.result)
        assertEquals("Three options found.", done.headline)
    }

    @Test fun somethingWaitingOnHimLeadsTheFeed() {
        val f = Feed.build(null, listOf(row(2, "question", "Which phone?"), row(3, "activity", "Waiting")), emptyList(), 1, emptySet(), true)
        assertEquals(FeedState.NEEDS_YOU, f.items.first().state)
        assertEquals("Needs you: Which phone?", f.headline)
    }

    @Test fun aReplyNobodyAskedForInThisCallIsSaidOnce() {
        val core = LiveAssistCore { 1_000L }
        core.connected()
        core.follow(3)
        val rows = listOf(row(3, "agent", "Old"), row(4, "agent", "Your upload is finished."))
        val out = core.rows(rows, false)
        assertEquals(1, out.size)
        // 8 Dec 2026: background, not read out: he did not ask about it in this call.
        assertTrue(out[0], out[0].contains("Your upload is finished.") && out[0].startsWith(LiveAssistCore.SILENT) && !out[0].startsWith(SpokenResult.HEAD))
        assertEquals(emptyList<String>(), core.rows(rows, false))
    }

    @Test fun aHandOffsReplyIsStillReadAsWritten() {
        val core = LiveAssistCore { 1_000L }
        core.connected()
        core.follow(3)
        core.handOff("send it", 3)
        val out = core.rows(listOf(row(4, "agent", "Sent to Thabo.")), false)
        assertEquals(SpokenResult.frame("Sent to Thabo."), out.single())
    }
}
