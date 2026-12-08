package com.past9.phoneaos.agent

import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The main agent's line of work in the chat: what its turns share while they run, one after another under the turn lock.
 *
 * There is one line and nothing is forked off it (8 Dec 2026, Ayanda: no branches, no "alongside" runs, no classifier).
 * A message he sends while a turn is running is queued in [notes]: the running turn reads it before its next step, and
 * whatever it did not get to starts the next turn. The agent itself decides whether to fold it in or hand it to a helper.
 */
class Line(val id: String) {
    /** Every tool call in one turn counts here: the main agent's hard ceiling (the tools that hand work to helpers excepted). */
    val calls = AgentRuntime.StepBudget(max = AgentRuntime.MAIN_TOOL_CALLS)
    /** API mode: the line's transcript so far, replaced after every step, so a forked helper can copy it without racing the loop. */
    @Volatile var snapshot: List<Msg> = emptyList()
    /** Subscription mode: the harness session this line is running in. */
    @Volatile var session: String? = null
    @Volatile var job: Job? = null
    /** True while the running turn is inside a harness (subscription): his queued messages then ride on its next tool result. */
    @Volatile var harness: Boolean = false
    /** A stop that is not his Stop (a new chat): its cancellation writes no "Stopped" line into the new chat. */
    @Volatile var quietStop: Boolean = false
    /** His messages sent while a turn was running, oldest first. Nothing is dropped: read mid-turn, or the next turn's. */
    val notes = ConcurrentLinkedQueue<Note>()

    /** One message waiting for the main agent: the words it hears, any photos, and the chat row it answers. */
    class Note(val text: String, val images: List<String> = emptyList(), val origin: Long? = null)
}

/** What a turn needs to know about who it is for: replies quote `origin`. */
class Turn(val line: Line) {
    @Volatile var origin: Long? = null
    @Volatile var late: Boolean = false
    /**
     * The last thing the agent said in this turn: what the phone carries to the user when the turn ends and the chat
     * is not in front of them (issue #15).
     */
    @Volatile var lastSaid: String? = null
}
