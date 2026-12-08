package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.*
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.MainThread
import com.past9.phoneaos.ui.screens.Row_
import com.past9.phoneaos.ui.screens.group
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A model that records every request and answers through a handler, which can hold a request open to keep a turn running. */
class GatedProvider : LlmProvider {
    override val name = "gated"
    val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, List<Msg>>>())
    var handler: suspend (system: String, msgs: List<Msg>) -> Msg = { _, _ -> say("ok") }
    override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
        calls += system to messages.toList()
        return Completion(handler(system, messages.toList()), "end_turn")
    }
    fun main() = calls.filter { !it.first.contains("You are a HELPER") }
    fun helper() = calls.filter { it.first.contains("You are a HELPER") }
}

/**
 * A message sent while the main agent is working (8 Dec 2026, Ayanda). No branches, no classifier: it goes to the running
 * main agent, which reads it before its next step, or it starts the next turn. It is never dropped, and Stop does not
 * cancel a message that has not run yet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainLineTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
    }

    private fun runtime(p: LlmProvider) = AgentRuntime(ApplicationProvider.getApplicationContext(), db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })
    private suspend fun idle(rt: AgentRuntime) { withTimeout(15_000) { rt.awaitIdle() } }
    private suspend fun until(ms: Long = 8_000, cond: suspend () -> Boolean) { withTimeout(ms) { while (!cond()) delay(15) } }
    private suspend fun chat() = db.chat().all().first()
    private suspend fun mainTurns() = db.chat().recentTurns("main", 200).reversed().map { Msg.fromJson(JSONObject(it.json)) }
    private fun firstUserText(m: List<Msg>) = m.last().text

    @Test fun aMessageSentMidTurnReachesTheRunningAgentBeforeItsNextStep() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val p = GatedProvider()
        p.handler = { _, msgs ->
            val results = msgs.count { m -> m.blocks.any { it is Block.ToolResult } }
            when {
                results == 0 -> call("now", JSONObject())
                results == 1 -> { gate.await(); call("now", JSONObject()) }
                else -> say("Done, and noted: ${msgs.last().text.substringAfter(AgentRuntime.WHILE_WORKING).trim().take(40)}")
            }
        }
        val rt = runtime(p)
        rt.send("research the flights")
        until { p.calls.size >= 2 }
        rt.send("also check trains")
        until { chat().count { it.kind == "user" } == 2 }
        gate.complete(Unit); idle(rt)

        // One turn only: the third step saw his new message, marked, in the message after the tool results.
        assertEquals(3, p.main().size)
        val third = p.main()[2].second.last()
        assertTrue(third.blocks.any { it is Block.ToolResult })
        assertTrue(third.text, third.text.contains("${AgentRuntime.WHILE_WORKING} also check trains"))
        // Nothing forked, nothing classified, nothing dropped: no branch rows, and both of his messages are in the chat.
        assertTrue(chat().none { it.kind == "branch" })
        assertEquals(listOf("research the flights", "also check trains"), chat().filter { it.kind == "user" }.map { it.text })
        // The transcript that is saved holds it too, so the next turn still knows he said it.
        assertTrue(mainTurns().any { m -> m.text.contains("also check trains") })
        // The reply quotes the newest message it answered.
        val reply = chat().last { it.kind == "agent" }
        assertEquals(chat().last { it.kind == "user" }.id, JSONObject(reply.meta).optLong("replyTo"))
    }

    @Test fun aMessageTheRunningTurnNeverReadStartsTheNextTurn() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val p = GatedProvider()
        p.handler = { _, msgs ->
            when (firstUserText(msgs)) {
                "what's on today?" -> { gate.await(); say("Two meetings.") }
                else -> say("plain reply to: ${firstUserText(msgs)}")
            }
        }
        val rt = runtime(p)
        rt.send("what's on today?")
        until { p.calls.size >= 1 }
        // Its only step is already asking the model: this message can't join it, so it waits for the next turn.
        rt.send("and tomorrow?")
        until { chat().count { it.kind == "user" } == 2 }
        gate.complete(Unit); idle(rt)
        assertEquals(2, p.main().size)
        assertEquals("and tomorrow?", p.main()[1].second.last().text)
        assertEquals(listOf("Two meetings.", "plain reply to: and tomorrow?"), chat().filter { it.kind == "agent" }.map { it.text })
    }

    @Test fun stopNeverCancelsAMessageThatHasNotRunYet() = runBlocking {
        val p = GatedProvider()
        p.handler = { _, msgs ->
            when (firstUserText(msgs)) {
                "book the restaurant" -> { CompletableDeferred<Unit>().await(); say("never") }
                else -> say("plain reply to: ${firstUserText(msgs)}")
            }
        }
        val rt = runtime(p)
        rt.send("book the restaurant")
        until { p.calls.size >= 1 }
        rt.send("what time is it in Tokyo?")
        until { chat().count { it.kind == "user" } == 2 }
        rt.stop()
        idle(rt)
        // He stopped the turn that was running; the message that had not run yet then ran as the next turn.
        assertTrue(chat().any { it.kind == "notice" && it.text.contains("Stopped") })
        assertEquals("what time is it in Tokyo?", p.main().last().second.last().text)
        assertTrue(chat().any { it.kind == "agent" && it.text == "plain reply to: what time is it in Tokyo?" })
    }

    @Test fun rapidMessagesAllReachTheAgentOnceAndInOrder() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val p = GatedProvider()
        p.handler = { _, msgs ->
            when (firstUserText(msgs)) {
                "a" -> { gate.await(); say("did a") }
                else -> say("next: ${firstUserText(msgs)}")
            }
        }
        val rt = runtime(p)
        rt.send("a")
        until { p.calls.size >= 1 }
        rt.send("b"); rt.send("c"); rt.send("d")
        until { chat().count { it.kind == "user" } == 4 }
        gate.complete(Unit); idle(rt)
        // Everything that waited became one next turn, in the order sent; nothing was dropped or answered twice.
        assertEquals(2, p.main().size)
        assertEquals("b\n\nc\n\nd", p.main()[1].second.last().text)
    }

    @Test fun oldBranchRowsStillLoadAndAreNeverDrawn() = runBlocking {
        // Rows written by the double-texting builds (before 8 Dec 2026), one of them still saying running.
        val user = db.chat().insert(ChatItem(kind = "user", text = "what's the weather?", meta = """{"own":true}"""))
        val branch = db.chat().insert(ChatItem(kind = "branch", text = "what's the weather?", meta = JSONObject().put("state", "running").put("relation", "parallel").put("origin", user).toString()))
        db.chat().insert(ChatItem(kind = "activity", text = "Looked up the weather", meta = JSONObject().put("tool", "web").put("branch", branch).toString()))
        val answer = db.chat().insert(ChatItem(kind = "agent", text = "Sunny, 24.", meta = JSONObject().put("replyTo", user).put("branch", branch).toString()))
        val p = GatedProvider(); val rt = runtime(p)
        rt.send("thanks"); idle(rt)
        val items = chat()
        assertEquals("the old rows are left as they were", "running", JSONObject(items.single { it.id == branch }.meta).getString("state"))
        val shown = items.filter { MainThread.shows(it) }.map { it.id }
        assertFalse(branch in shown)
        assertTrue("the old branch's answer was an answer to him", answer in shown)
        val drawn = group(items, background = MainThread.hidden(items)).flatMap { r -> when (r) { is Row_.Single -> listOf(r.item.kind); is Row_.Steps -> r.items.map { it.kind }; else -> emptyList() } }
        assertFalse(drawn.contains("branch"))
    }

    @Test fun aForkHelperStartsWithTheMainConversation() = runBlocking {
        val p = GatedProvider()
        p.handler = { system, msgs ->
            when {
                system.contains("You are a HELPER") -> say("helper result")
                msgs.last().text == "plan the Durban trip like we said" -> call("delegate", JSONObject().put("tasks", JSONArray(listOf("Draft the day-by-day plan"))).put("fork", true))
                msgs.last().blocks.any { it is Block.ToolResult } -> say("A helper is drafting it.")
                else -> say("ok")
            }
        }
        val rt = runtime(p)
        rt.send("plan the Durban trip like we said"); idle(rt)
        val first = p.helper().first().second
        assertEquals("it starts with his message to the main agent", "plan the Durban trip like we said", first.first().text)
        assertTrue("and its own job after the copied conversation", first.last().text.contains(AgentRuntime.FORKED_BRIEF) && first.last().text.contains("Draft the day-by-day plan"))
        assertTrue(JSONObject(chat().single { it.kind == "helper" }.meta).optBoolean("fork"))
        // The delegate tool says it is rare and costly; the main prompt says so too.
        val spec = rt.tools().single { it.spec.name == "delegate" }.spec
        assertTrue(spec.toString(), spec.toString().contains("RARELY"))
        assertTrue(p.main().first().first.contains("rarely needed and costly"))
    }

    @Test fun newChatEndsTheRunningTurnQuietlyAndOpensClean() = runBlocking {
        val p = GatedProvider()
        p.handler = { _, msgs -> if (firstUserText(msgs) == "old question") { CompletableDeferred<Unit>().await(); say("never") } else say("fresh") }
        val rt = runtime(p)
        rt.newChatOnComputer = { com.past9.phoneaos.remote.NewChatOutcome.NOT_LINKED }
        rt.send("old question")
        until { p.calls.size >= 1 }
        rt.send("queued in the old chat")
        until { chat().count { it.kind == "user" } == 2 }
        rt.clearChat(); idle(rt)
        assertEquals("no Stopped line, nothing of the old chat", emptyList<ChatItem>(), chat())
        assertTrue("and no old transcript for the next turn", mainTurns().isEmpty())
        rt.send("hello again"); idle(rt)
        assertEquals("hello again", p.main().last().second.single().text)
    }

    // ---- subscription: the harness takes one prompt per turn ----------------------------------

    /** A harness turn that calls the phone's "now" tool once its gate opens, the way Claude Code calls our MCP tools. */
    private inner class FakeEngine(val rt: () -> AgentRuntime, val gate: CompletableDeferred<Unit>) : SubscriptionEngine {
        val prompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val toolResults = java.util.Collections.synchronizedList(mutableListOf<String>())
        val forks = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        override val ready = true
        override val canFork = true
        override fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String, images: List<String>, model: String?, role: String): Flow<JSONObject> = flow {
            prompts += prompt
            emit(JSONObject().put("type", "session").put("id", "sess-main"))
            if (role == "main" && prompts.size == 1) {
                gate.await()
                toolResults += rt().tools().single { it.spec.name == "now" }.run(JSONObject(), quiet)
            }
            emit(JSONObject().put("type", "text").put("text", "done: ${prompt.take(30)}"))
            emit(JSONObject().put("type", "done").put("ok", true))
        }
        override fun forkTurn(prompt: String, system: String, parent: String, mcpUrl: String, mcpToken: String, images: List<String>, model: String?, role: String): Flow<JSONObject> {
            forks += parent to role
            return turn(prompt, system, null, mcpUrl, mcpToken, images, model, role)
        }
    }

    @Test fun onASubscriptionTheMessageRidesOnTheNextToolResult() = runBlocking {
        settings.setMode(PowerMode.SUBSCRIPTION)
        val gate = CompletableDeferred<Unit>()
        lateinit var rt: AgentRuntime
        val engine = FakeEngine({ rt }, gate)
        rt = runtime(GatedProvider()).also { it.subscription = engine }
        rt.send("find me a plumber")
        until { engine.prompts.size >= 1 }
        rt.send("one who works weekends")
        until { chat().count { it.kind == "user" } == 2 }
        gate.complete(Unit); idle(rt)
        assertEquals("one harness turn: the message joined it", 1, engine.prompts.size)
        assertTrue(engine.toolResults.single(), engine.toolResults.single().contains("${AgentRuntime.WHILE_WORKING} one who works weekends"))
    }
}
