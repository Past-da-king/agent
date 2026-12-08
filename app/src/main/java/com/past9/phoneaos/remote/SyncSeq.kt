package com.past9.phoneaos.remote

import org.json.JSONObject

/**
 * Which change-log number this phone may write down as "everything up to here is in my copy" (8 Dec 2026).
 *
 * The phone used to apply each live change in a coroutine of its own and then save the change's number whether the
 * apply worked or not. A change that failed, or one still running when a later one had already saved a higher number,
 * was skipped for good: the next catch-up (data.since) started past rows the phone never got, and the chat had holes.
 *
 * The rule now: the number saved is the highest one with nothing missing or failed below it. A change that fails to
 * apply stops the number where it is, so the next catch-up asks for it again. Changes are applied one at a time, in the
 * order the socket brought them.
 *
 * Two kinds of computer send these numbers:
 *  - a new one stamps each change with ITS OWN number ([SeqStamp.own], wire field `changeSeq`): exact;
 *  - one up to 0.2.160 stamps each change with the newest number in its log when it went out ([SeqStamp.stamp],
 *    field `seq`). A change sent in a batch carries the batch's LAST number, so saving it as soon as the first of the
 *    batch lands would skip the rest if the link dropped in between. Such a number is saved only once it is safe: when
 *    a change with a higher number arrives (the socket keeps order, so the whole earlier batch came before it), or when
 *    the stream has been quiet with the socket still up ([quiet]).
 *
 * While a connection catches up ([beginSync]), live changes are applied but save nothing: the catch-up's own cursor
 * ([endSync]) is exact, and only then can a live number above it count.
 */
internal class SeqLedger(start: Long = -1L) {
    /** The number written down: everything at or below it is in the phone's copy. */
    @Volatile var saved: Long = start
        private set
    /** A change failed since the last catch-up: nothing more is written down until a catch-up starts from [saved] again. */
    @Volatile var blocked = false
        private set
    /** Old computer: the newest stamp applied that is not yet known to be safe. */
    private var unconfirmed = -1L
    private var syncing = false
    private var syncOwn = -1L
    private var syncStamp = -1L

    /** A connection starts over from [seq] (the number kept for that computer). */
    @Synchronized fun restart(seq: Long) { saved = seq; blocked = false; unconfirmed = -1L; syncing = false; syncOwn = -1L; syncStamp = -1L }

    /** A catch-up (or a fresh first read) is under way: live changes are applied but do not move the number. */
    @Synchronized fun beginSync() { syncing = true; syncOwn = -1L; syncStamp = -1L; blocked = false; unconfirmed = -1L }

    /**
     * The catch-up ended. [cursor] is what it read up to (exact), or null when it did not get everything (a change in
     * it failed): then the number stays where it was and the next catch-up asks again. Returns the number to save, or
     * null when it did not move.
     */
    @Synchronized fun endSync(cursor: Long?): Long? {
        syncing = false
        if (cursor == null || blocked) { blocked = true; syncOwn = -1L; syncStamp = -1L; return null }
        val before = saved
        saved = maxOf(saved, cursor)
        // A live change of a new computer that landed during the catch-up, above its cursor, is exact too: every change
        // between the cursor and it came on the same socket before it.
        if (syncOwn > saved) saved = syncOwn
        // An old computer's stamp still waits for proof.
        if (syncStamp > saved) unconfirmed = syncStamp
        syncOwn = -1L; syncStamp = -1L
        return if (saved != before) saved else null
    }

    /**
     * A page of a catch-up all applied, and its cursor is exact: held now, so a drop on the next page resumes from it.
     * Only while nothing has failed. Returns the number to save, or null.
     */
    @Synchronized fun progress(cursor: Long): Long? {
        if (blocked || cursor <= saved) return null
        saved = cursor
        return saved
    }

    /** One live change was applied ([ok]) or failed. Returns the number to save now, or null. */
    @Synchronized fun applied(seq: SeqStamp, ok: Boolean): Long? {
        if (!ok) { blocked = true; unconfirmed = -1L; return null }
        if (blocked) return null
        if (syncing) {
            if (seq.own != null) syncOwn = maxOf(syncOwn, seq.own) else if (seq.stamp != null) syncStamp = maxOf(syncStamp, seq.stamp)
            return null
        }
        if (seq.own != null) {
            if (seq.own <= saved) return null
            saved = seq.own; unconfirmed = -1L
            return saved
        }
        val stamp = seq.stamp ?: return null
        if (unconfirmed in 0 until stamp) {
            // A higher stamp: the batch the earlier one closed has all arrived.
            val safe = unconfirmed
            unconfirmed = stamp
            if (safe > saved) { saved = safe; return saved }
            return null
        }
        if (stamp > saved) unconfirmed = maxOf(unconfirmed, stamp)
        return null
    }

    /** The stream went quiet with the socket still up: the last stamp's batch has all arrived. */
    @Synchronized fun quiet(): Long? {
        if (blocked || syncing || unconfirmed <= saved) return null
        saved = unconfirmed; unconfirmed = -1L
        return saved
    }
}

/** The numbers a change arrived with: its own (a new computer) and/or the log's newest when it went out (any computer). */
internal data class SeqStamp(val own: Long?, val stamp: Long?) {
    companion object {
        /** From a data.changed payload or one entry of a data.since answer. */
        fun of(o: JSONObject): SeqStamp = SeqStamp(
            o.optLong("changeSeq", -1L).takeIf { it >= 0 },
            o.optLong("seq", -1L).takeIf { it >= 0 },
        )
    }
}

/**
 * A change that keeps failing to apply would hold the number back for ever, and every reconnect would fetch the same
 * changes again until the computer gave up and sent a reset. After [limit] failed tries the same change counts as
 * applied (and says so in the log): one bad row must not cost him the rest of the chat.
 */
internal class ApplyStrikes(private val limit: Int = 3) {
    private val strikes = HashMap<String, Int>()

    /** It failed again: true when it has now failed too often and is to be passed over. */
    @Synchronized fun failed(key: String): Boolean {
        val n = (strikes[key] ?: 0) + 1
        if (n >= limit) { strikes.remove(key); return true }
        strikes[key] = n
        if (strikes.size > 500) strikes.keys.firstOrNull()?.let { strikes.remove(it) }
        return false
    }

    @Synchronized fun succeeded(key: String) { strikes.remove(key) }

    companion object {
        /** Which change this is, for counting its failures. */
        fun keyOf(o: JSONObject): String {
            val id = o.optString("id").ifBlank { o.optJSONObject("row")?.optString("id").orEmpty() }
            val own = o.optLong("changeSeq", -1L)
            return o.optString("entity") + ":" + id + if (own >= 0) "@$own" else ""
        }
    }
}
