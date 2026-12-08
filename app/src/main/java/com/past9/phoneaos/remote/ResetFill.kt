package com.past9.phoneaos.remote

import org.json.JSONObject

/**
 * After a fresh read (a sync reset, a catch-up the computer refused, a new connection) the phone holds only the newest
 * 20 messages on mobile data or 400 on Wi-Fi, beside the older rows it already had. Whatever lay between the two stayed
 * missing for ever, because Load earlier only pages back from the OLDEST row held (8 Dec 2026 audit).
 *
 * The rule now: no silent hole. After a fresh read, if the rows it brought do not reach back to the newest row the phone
 * held before, it pages backwards until they do (bounded: [maxPages] pages of [pageRows]). On mobile data nothing more is
 * fetched up front. Whatever is still not joined up is dropped from the phone (the stale tail): then Load earlier pages
 * back from the oldest row held, which is the edge of what was read, and fetches the rest when he scrolls up to it.
 */
internal class ResetFill(
    /**
     * One page of the main chat older than [before] and, on a computer that takes it, newer than [after] (data.page):
     * its rows, whether there are more, and where the next page starts.
     */
    private val page: suspend (before: Long, limit: Int, after: Long) -> Page?,
    /** Keep these rows in the phone's copy. */
    private val put: suspend (List<JSONObject>) -> Unit,
    private val pageRows: Int = PAGE_ROWS,
    private val maxPages: Int = MAX_PAGES,
) {
    /** [next]: where the next page starts, when the computer says (it may walk past rows a phone never shows). */
    data class Page(val rows: List<JSONObject>, val more: Boolean, val next: Long? = null)

    /** What was done: whether the read now joins the rows held before, and the oldest time it reaches back to. */
    data class Outcome(val joined: Boolean, val oldestAt: Long, val more: Boolean, val pages: Int)

    /**
     * [heldNewestAt]: the newest of the computer's messages the phone held BEFORE the fresh read (null: it held none).
     * [loadedOldestAt]: the oldest message the fresh read brought (null: it brought none). [more]: the computer has older.
     * [fetch]: page backwards now (Wi-Fi); false on mobile data.
     */
    suspend fun run(heldNewestAt: Long?, loadedOldestAt: Long?, more: Boolean, fetch: Boolean): Outcome {
        if (heldNewestAt == null || loadedOldestAt == null) return Outcome(true, loadedOldestAt ?: 0L, more, 0)
        val held: Long = heldNewestAt
        var oldest: Long = loadedOldestAt
        var older = more
        var pages = 0
        // Joined: the read reaches back to (or past) the newest row held before, or the computer has nothing older.
        fun joined() = !older || oldest <= held
        while (fetch && !joined() && pages < maxPages) {
            // A computer from 0.2.169 on stops the page at [heldNewestAt] itself (its "more" is then false at the join);
            // an older one ignores the bound and the walk stops on the times.
            val p = page(oldest, pageRows, held) ?: break
            pages++
            if (p.rows.isNotEmpty()) put(p.rows)
            older = p.more
            val at = p.next ?: p.rows.minOfOrNull { it.optLong("createdAt", Long.MAX_VALUE) }
            // Nothing came and no word of where to go on: there is nothing older.
            if (at == null) { older = false; break }
            // A page that cannot move the edge: stop rather than ask the same thing again.
            if (at >= oldest) break
            oldest = at
        }
        return Outcome(joined(), oldest, older, pages)
    }

    companion object {
        const val PAGE_ROWS = 100
        /** At most this many pages after one fresh read (800 rows): beyond that the stale tail goes instead. */
        const val MAX_PAGES = 8
    }
}
