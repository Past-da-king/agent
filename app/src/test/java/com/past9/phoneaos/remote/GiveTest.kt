package com.past9.phoneaos.remote

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.MainThread
import com.past9.phoneaos.ui.NewBelow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Give to a helper": what may be given, his default, and what is kept on the phone. */
@RunWith(RobolectricTestRunner::class)
class GiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun row(kind: String, text: String, meta: String = "{}", rid: String = "send-m1") = ChatItem(1, kind, text, RemoteRows.withRid(meta, rid), 1)
    private val one = GiveModel("a1", "alpha", "First account · alpha"); private val two = GiveModel("b2", "beta", "Second account · beta")

    @Test fun onlyHisOwnFinishedMessageMayBeGiven() {
        assertTrue(Give.mayGive(row("user", "Look into this")))
        assertFalse(Give.mayGive(row("agent", "Done")))
        assertFalse(Give.mayGive(row("user", "from a helper", """{"via":{"from":"helper","name":"Builder"}}""")))
        assertFalse(Give.mayGive(row("user", "half of it", """{"voice":{"file":"t.wav"},"dictation":{"id":"t","pending":true}}""")))
        assertFalse(Give.mayGive(row("user", "   ")))
    }

    @Test fun choicesAndTheDefault() {
        val o = JSONObject("""{"models":[{"account":"a1","model":"alpha","name":"First account · alpha","ready":true},{"account":"b2","model":"beta","name":"Second account · beta","ready":false,"why":"Signed out"}],"default":{"account":"a1","model":"alpha"}}""")
        val c = GiveChoices.of(o)!!
        assertEquals(listOf("alpha", "beta"), c.models.map { it.title }); assertEquals("First account", c.models[0].under)
        assertEquals("a1", c.default?.account); assertFalse(c.models[1].ready)
        assertNull("nothing is chosen for a new user", GiveChoices.of(JSONObject(o.toString()).put("default", JSONObject.NULL))!!.default)
        assertNull("a default that is not in the list is none", GiveChoices.of(JSONObject(o.toString()).put("default", JSONObject().put("account", "z").put("model", "y")))!!.default)
        assertEquals(c, GiveChoices.of(c.toJson()))
        assertNull(GiveChoices.of(JSONObject()))
    }

    @Test fun aSecondTapIsNotASecondHelperButAnotherModelIs() {
        val waiting = Giving("give-1", "send-m1", "alpha", 1_000, "a1", "alpha")
        assertFalse(Give.mayStart(listOf(waiting), "send-m1", two, 60_000))
        val done = waiting.copy(state = Giving.State.DONE)
        assertFalse(Give.mayStart(listOf(done), "send-m1", one, 2_000))
        assertTrue(Give.mayStart(listOf(done), "send-m1", two, 2_000))
        assertTrue(Give.mayStart(listOf(done), "send-m1", one, 60_000))
        assertTrue(Give.mayStart(listOf(waiting), "send-m2", one, 2_000))
    }

    @Test fun aTapSurvivesTheAppBeingStoppedAndNothingWaitingIsDropped() {
        val f = tmp.newFile(); val store = GiveStore(f)
        store.update { it.copy(choices = GiveChoices(listOf(one, two), two), all = listOf(Giving("give-1", "send-m1", "beta", 5, "b2", "beta"), Giving("reply-1", "give-0", "Add up", 6, text = "And March"))) }
        assertEquals(store.state.value, GiveStore(f).state.value)
        store.settle("reply-1", Giving.State.DONE)
        assertEquals("his words are not kept once they landed", "", GiveStore(f).state.value.all[1].text)
        assertEquals(1, Give.trim(List(250) { Giving("give-$it", "s", "n", 1, state = Giving.State.DONE) } + Giving("give-w", "s", "n", 1)).count { it.state == Giving.State.WAITING })
        f.writeText("junk"); assertEquals(GiveState(), GiveStore(f).state.value)
    }

    @Test fun aHelpersAnswerIsAMessageInTheMainThreadAndHisReplyIsHis() {
        val meta = """{"visibility":"foreground","helperAnswer":{"id":"give-1","name":"Add up","model":"First account · alpha","state":"done"}}"""
        assertEquals(HelperAnswer("give-1", "Add up", "First account · alpha", "done"), Give.answerOf(meta))
        assertTrue(MainThread.shows("notice", "42", meta)); assertTrue(NewBelow.isMessageRow("notice", "42", meta))
        assertFalse("a plain notice is still not a message", NewBelow.isMessageRow("notice", "Reconnected", "{}"))
        val mine = """{"visibility":"foreground","toHelper":{"id":"give-1","name":"Add up"}}"""
        assertEquals("give-1" to "Add up", Give.replyTo(mine)); assertNull(Give.answerOf(mine)); assertTrue(MainThread.shows("notice", "more", mine))
        assertEquals("send-m1", Give.givenFrom(row("helper", "x", """{"given":"send-m1"}""", "give-1")))
    }
}
