package com.past9.phoneaos

import com.past9.phoneaos.assist.LiveAssistCore
import com.past9.phoneaos.voice.SpokenResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8 Dec 2026: Live read out a card's layout code ("-lang root = Stack([card]) ...") from the agent's answer and he could
 * not stop it. Code blocks are for the screen, answers are about 40 seconds at most, and talking over it stops it.
 */
class SpokenShortTest {

    @Test fun aCardsCodeIsNeverReadAloud() {
        val answer = "I can't see your bank live. The last figures are from 28 Nov.\n\n```openui-lang\nroot = Stack([card])\ncard = Card([head, rows])\n```\n\nAsk me again after you send a new screenshot."
        val s = SpokenResult.speakable(answer)
        assertFalse(s, s.contains("Stack(") || s.contains("lang") || s.contains("root ="))
        assertTrue(s, s.contains("The details are in the chat"))
        assertTrue(s, s.contains("28 Nov") && s.contains("new screenshot"))
    }

    @Test fun anUnclosedBlockIsDroppedToo() {
        val s = SpokenResult.speakable("Here it is.\n```openui-lang\nroot = Stack([card])\ncard = Card([")
        assertFalse(s, s.contains("Stack("))
        assertTrue(s, s.startsWith("Here it is."))
    }

    @Test fun aLongAnswerIsCutToAboutFortySeconds() {
        val long = (1..80).joinToString(" ") { "Sentence number $it is here." }
        val f = SpokenResult.frame(long)
        assertTrue(f.length < SpokenResult.MAX_CHARS + 200)
        assertTrue(f.contains(SpokenResult.REST))
    }

    @Test fun talkingOverItStopsItAndItDoesNotGoBack() {
        assertTrue(SpokenResult.RULE.contains("If they speak while you read it, stop at once"))
    }

    @Test fun itStaysSilentWhenHeTalksToSomeoneElse() {
        val p = LiveAssistCore.systemPrompt("Hina", "Ayanda", true)
        assertTrue(p, p.contains("When they are talking to someone else"))
    }
}
