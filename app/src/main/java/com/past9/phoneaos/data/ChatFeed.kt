package com.past9.phoneaos.data

import com.past9.phoneaos.ui.MainThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform

/**
 * What the screens hold of the main chat: its newest rows, never all of it.
 *
 * 30 Dec 2026, "it keeps crashing when I'm typing": the app followed `SELECT * FROM chat_items`. A linked phone keeps
 * every message and step the computer sends, so each row that arrived read the whole history into memory again and parsed
 * every row's JSON on the UI thread. Past some thousands of rows that took longer than the gap between two rows, the UI
 * thread never came back to the keyboard, and Android closed the app (ANR). Now the rows are bounded ([TAIL], more on
 * Earlier messages), what has to be worked out from them is worked out off the UI thread, and a burst of rows is drawn a
 * few times a second instead of once each. Nothing is deleted: the rest stays in the database.
 */
data class ChatFeed(
    /** The rows of the thread, unbroken from the oldest one held to the newest. */
    val chat: List<ChatItem> = emptyList(),
    /** [chat], and before it the older cards and working helpers (Needs you, Approvals, Profile). */
    val all: List<ChatItem> = emptyList(),
    /** Older rows are in the database: Earlier messages reaches them. */
    val more: Boolean = false,
    /** The rows the thread leaves out ([MainThread.hidden]). */
    val hidden: Set<Long> = emptySet(),
) {
    companion object {
        /** How many rows the chat opens with, and how many more each time he goes further back. */
        const val TAIL = 600
        /** The chat reaches further back by itself until this many messages can be shown, up to [MOST] rows held. */
        const val MIN_SHOWN = 30
        const val MOST = 4800
        /** The least time between two redraws of the chat while rows pour in. */
        const val PACE_MS = 120L

        /**
         * The least time between two reads of [limit] rows. Each read brings all of them, so with much of the history
         * reached back to, 120 ms filled the memory faster than it was cleaned and the UI thread waited for it (31 Dec 2026,
         * measured: over a second a minute with a 128 MB heap). A single row after a quiet moment still shows at once.
         */
        fun pace(limit: Int): Long = (PACE_MS * limit / TAIL).coerceIn(PACE_MS, 1_000L)

        /**
         * [rows] with the ones that did not change since [held] handed over again as they are, and every row's meta
         * parsed, all off the UI thread: a new row then costs the screen that one row, not all of them.
         */
        fun keep(rows: List<ChatItem>, held: Map<Long, ChatItem>): List<ChatItem> =
            rows.map { row -> (held[row.id]?.takeIf { it == row } ?: row).also { it.json } }

        /**
         * [rows]: what [ChatDao.tail] gave for [limit] + 1. [turnOf]: the message before a row, so a turn the cut goes
         * through keeps its audience and a background turn's steps don't show up in the thread.
         */
        suspend fun of(rows: List<ChatItem>, limit: Int, turnOf: suspend (Long) -> ChatItem? = { null }): ChatFeed {
            val more = rows.size > limit
            val chat = if (more) rows.subList(rows.size - limit, rows.size).toList() else rows
            val turn = if (more && chat.first().kind != "user") turnOf(chat.first().id) else null
            return ChatFeed(chat, rows, more, MainThread.hidden(if (turn == null) chat else listOf(turn) + chat) - setOfNotNull(turn?.id))
        }

        /**
         * Where the thread starts when it shows the last [window] rows. Steps fold into one line, so a long stretch of
         * them is not counted as a screenful: it goes back until there are messages to read.
         */
        fun start(items: List<ChatItem>, window: Int): Int {
            var i = (items.size - window).coerceAtLeast(0)
            var said = (i until items.size).count { items[it].kind != "activity" }
            while (i > 0 && said < MIN_SHOWN) if (items[--i].kind != "activity") said++
            return i
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        fun follow(dao: ChatDao, limit: Flow<Int>): Flow<ChatFeed> = limit.distinctUntilChanged().flatMapLatest { asked ->
            val reach = MutableStateFlow(asked)
            reach.flatMapLatest { n ->
                var held = emptyMap<Long, ChatItem>()
                dao.tail(n + 1).conflate().transform { read ->
                    val rows = keep(read, held)
                    held = rows.associateBy { it.id }
                    val feed = of(rows, n, dao::userBefore)
                    // A busy night of helper steps, which the thread leaves out, must not leave him an empty chat.
                    if (feed.more && feed.chat.count { it.kind != "activity" && it.id !in feed.hidden } < MIN_SHOWN && n < MOST) reach.value = n * 2
                    else { emit(feed); delay(pace(n)) }
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }
}
