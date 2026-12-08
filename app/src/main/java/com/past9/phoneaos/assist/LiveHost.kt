package com.past9.phoneaos.assist

import android.content.Context
import android.util.Log
import com.past9.phoneaos.App
import com.past9.phoneaos.remote.RemoteHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one live voice session, kept apart from the sheet that shows it. The sheet attaches to it and can go away (to a
 * floating bubble) while it keeps listening and talking, held in the foreground by [LiveService]. It also follows the
 * chat rows itself, so an answer, a question or an approval reaches the voice whether or not the sheet is on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object LiveHost {
    private const val TAG = "LiveHost"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var assistant: LiveAssistant? = null
    private var follow: Job? = null
    private var contextJob: Job? = null
    private var away: Job? = null

    private val _view = MutableStateFlow(LiveView())
    /** What the sheet and the bubble draw. */
    val view: StateFlow<LiveView> = _view

    private val _minimised = MutableStateFlow(false)
    /** True while the sheet is a bubble. */
    val minimised: StateFlow<Boolean> = _minimised

    private val _ended = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** The session ended: blank when on purpose, else why it could not start or broke. */
    val ended: SharedFlow<String> = _ended

    @Volatile var source: String = AssistEntry.SIDE_KEY
        private set

    val active: Boolean get() = assistant?.active == true

    private val _feed = MutableStateFlow(Feed())
    /** What the agent is doing, for the overlay while he is in another app. */
    val feed: StateFlow<Feed> = _feed
    private val job = MutableStateFlow<FeedJob?>(null)
    private var feedJob: Job? = null

    private val own = MutableStateFlow<List<FeedItem>>(emptyList())
    private var ownN = 0

    /** A step Live took itself: a running line is replaced by how it ended. */
    fun did(step: String, state: FeedState) {
        val last = own.value.lastOrNull()
        own.value = if (state != FeedState.RUNNING && last?.state == FeedState.RUNNING && last.text == step) own.value.dropLast(1) + last.copy(state = state)
        else (own.value + FeedItem("l" + ownN++, step, state, "Live")).takeLast(Feed.MAX_ITEMS)
    }

    /** "Listen with me" came on (with the sound to mix in) or went off. */
    fun listening(mix: com.past9.phoneaos.voice.PlaybackMix?) { assistant?.listenAlong(mix) }

    /** Whether Live is really seeing the screen, and how many frames have gone: only frames that reached it count. */
    fun seeing(s: Seeing, frames: Int) { assistant?.seeing(s, frames) }

    /** Live handed a job off. */
    fun job(request: String) { job.value = FeedJob(request) }

    /** Whether it reached the agent. */
    fun jobSent(request: String, ok: Boolean) { if (job.value?.request == request) job.value = FeedJob(request, ok) }

    /** Starts the session if none is running. Needs the microphone permission already. */
    fun start(context: Context, from: String) {
        if (active) return
        val app = context.applicationContext
        val g = App.graph(app)
        away?.cancel(); away = null
        source = from
        _view.value = LiveView()
        _minimised.value = false
        AssistEntry.setListening(true)
        LiveService.start(app)
        val a = LiveAssistant(app, g, scope, { source }, { _minimised.value }, { v -> _view.value = v }, { why -> scope.launch { finished(app, why) } })
        assistant = a
        follow?.cancel()
        follow = scope.launch {
            val rows = RemoteHub.session.flatMapLatest { (it?.db ?: g.db).chat().all() }
            val working = RemoteHub.session.flatMapLatest { it?.status ?: g.runtime.status }
            combine(rows, working) { r, w -> r to w.working }.collect { (r, w) -> assistant?.onRows(r, w) }
        }
        // What is going on (questions waiting, agents at work) follows the session: a card changing reaches the voice and the strip.
        contextJob?.cancel()
        contextJob = scope.launch { AssistContextSource.updates(app, g, a.core.refs).distinctUntilChanged().conflate().collect { assistant?.onContext(it) } }
        a.start()
        followFeed(g)
    }

    /** The feed follows the same chat rows and helper cards the app draws, from the start of this call on. */
    private fun followFeed(g: com.past9.phoneaos.Graph) {
        feedJob?.cancel()
        job.value = null
        own.value = emptyList()
        _feed.value = Feed()
        feedJob = scope.launch {
            var after: Long? = null
            var old: Set<String>? = null
            val rows = RemoteHub.session.flatMapLatest { (it?.db ?: g.db).chat().all() }
            val working = RemoteHub.session.flatMapLatest { it?.status ?: g.runtime.status }
            // On mobile data the computer streams the helper cards only while somebody is watching them.
            val cards = RemoteHub.session.flatMapLatest { s -> s?.setHelpersOpen(true); s?.cards ?: flowOf(null) }
            combine(rows, working, cards, job, own) { r, w, c, j, mine ->
                val from = after ?: (r.lastOrNull()?.id ?: 0L).also { if (r.isNotEmpty()) after = it }
                val before = old ?: c?.filter { !it.working }?.map { it.row }?.toSet()?.also { old = it }
                val f = Feed.build(j, r, c.orEmpty(), from, before.orEmpty(), w.working)
                f.copy(items = (mine + f.items).takeLast(Feed.MAX_ITEMS), working = f.working || mine.lastOrNull()?.state == FeedState.RUNNING)
            }.collect { _feed.value = it }
        }
    }

    /** After the call: the agent's late replies are notified (the next call reads them out). */
    private fun watchAway(app: Context) {
        away?.cancel()
        val g = App.graph(app)
        away = scope.launch {
            val notified = HashSet<Long>()
            val rows = RemoteHub.session.flatMapLatest { (it?.db ?: g.db).chat().all() }
            rows.collect { r ->
                if (active) return@collect
                val p = LivePending.peek(app, System.currentTimeMillis()) ?: return@collect
                LiveTruth.missed(r, p.base, p.told + notified).forEach { row ->
                    notified += row.id
                    val name = g.settings.state.value.agentName.takeIf { it.isNotBlank() && it != "Your agent" } ?: "Your agent"
                    runCatching { g.phone.notify("$name replied", row.text.take(300)) }
                }
            }
        }
    }

    private fun finished(app: Context, why: String) {
        Log.i(TAG, "ended ${why.take(80)}")
        watchAway(app)
        assistant = null
        follow?.cancel(); follow = null
        contextJob?.cancel(); contextJob = null
        feedJob?.cancel(); feedJob = null
        ListenService.stop(app)
        RemoteHub.session.value?.setHelpersOpen(false)
        _minimised.value = false
        AssistEntry.setListening(false)
        LiveService.stop(app)
        _ended.tryEmit(why)
    }

    fun end(reason: String = "") { assistant?.end(reason) }

    fun mute(on: Boolean) { assistant?.mute(on) }

    /** Wait-for-me: tap to talk / I'm done. */
    fun turn() { assistant?.toggleTurn() }

    /** He picked which waiting question his answer is for (the choice sheet), or closed the sheet without picking. */
    fun pickAsk(ask: CtxAsk, answer: String) { assistant?.pickAsk(ask, answer) }
    fun dismissChoice() { assistant?.dismissChoice() }

    /** The sheet becomes a bubble. The caller closes the sheet. */
    fun minimise() { if (active) _minimised.value = true }

    /** The sheet is on screen again: no bubble. */
    fun attached() { _minimised.value = false }

    /**
     * The bubble was tapped. The screen is read first, while he is still in the other app, so the sheet that opens over
     * it knows what is there now; then the sheet opens.
     */
    fun expand(context: Context) {
        val app = context.applicationContext
        scope.launch {
            withTimeoutOrNull(1_500) { AssistScreenNow.capture(app) }
            _minimised.value = false
            runCatching { app.startActivity(AssistEntry.intent(app, source)) }.onFailure { Log.w(TAG, "could not open the sheet: ${it.message}") }
        }
    }
}
