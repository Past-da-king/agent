package com.past9.phoneaos.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.room.withTransaction
import com.past9.phoneaos.App
import com.past9.phoneaos.BuildConfig
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.agent.sharedHttp
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.ChatOnScreen

import com.past9.phoneaos.ui.HelperLive
import com.past9.phoneaos.ui.HelperView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** This phone as the computer should know it: its name, phone or tablet, and its screen in dp right now. */
fun phoneFacts(context: Context): DeviceFacts {
    val c = context.resources.configuration
    val name = runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL
    return DeviceFacts(name, Pairing.kindFor(c.smallestScreenWidthDp), BuildConfig.VERSION_NAME, c.screenWidthDp, c.screenHeightDp)
}

/** What the agent runtime hands over while the phone is linked: the computer runs the turns. */
interface RemoteSink {
    fun send(text: String, images: List<String>, quiet: Boolean)
    /** With files of any kind (a shared voice note, PDF or document): they must reach the computer with the message. */
    fun send(text: String, images: List<String>, files: List<String>, quiet: Boolean) = send(text, images, quiet)
    /** Returns once the computer accepted it; throws when it did not. */
    suspend fun sendAccepted(text: String, images: List<String>) = send(text, images, false)
    suspend fun sendAccepted(text: String, images: List<String>, files: List<String>) = sendAccepted(text, images)
    fun answer(itemId: Long, option: String)
    fun stop()
    fun stopHelper(id: Long): Boolean
    /** He swiped a helper row away: it is stopped if it still runs, and the phone's own copy reads ended (HelperLive.dismissed). */
    fun dismissHelper(id: Long) {}
}

/** Where the link stands, for the strip at the top of the screen. */
sealed interface LinkState {
    data object Connecting : LinkState
    data class Connected(val brain: BrainRef, val url: String) : LinkState
    /** Nobody can answer. [rescan]: only linking again fixes it (the computer forgot this phone, or its certificate changed). */
    data class NoAgents(val why: String, val rescan: Boolean = false) : LinkState
    /** The last try failed for [why]; the next one is at [atMs] (Retry tries now). */
    data class Retrying(val why: String, val atMs: Long) : LinkState
    data object Paused : LinkState
}

/** How long to wait before try number [failures] (1, 2, 4 ... 30 s, give or take a fifth so phones do not march in step). */
internal fun backoffMs(failures: Int, random: Double = Math.random()): Long {
    if (failures <= 0) return 0
    val base = minOf(RemoteSession.MAX_BACKOFF_MS, 1_000L shl minOf(failures - 1, 15))
    return (base * (0.8 + 0.4 * random)).toLong().coerceAtMost(RemoteSession.MAX_BACKOFF_MS)
}

/** What the screen says for each way a link fails: what happened and what to do. */
internal fun linkReason(problem: LinkProblem, name: String): String = when (problem) {
    LinkProblem.Unpaired -> "$name no longer knows this phone. Scan its QR code again: Settings, Linked devices, Link to a different computer."
    LinkProblem.CertChanged -> "$name's certificate changed since this phone was linked. Scan its QR code again to trust it."
    LinkProblem.Unreachable -> "Can't reach $name. Is the Agent app open there, with Devices on, on the same network?"
    LinkProblem.Dropped -> "The link to $name dropped."
}

/** The phone's link to its brains. One per link; [RemoteHub] owns it. */
class RemoteSession(private val app: Context, link: Link, val db: AppDb) : RemoteSink {
    @Volatile var link: Link = link
        private set
    val ids = RemoteIds()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = ConcurrentHashMap<String, OkHttpClient>()
    private val kick = Channel<Unit>(Channel.CONFLATED)

    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state
    private val _status = MutableStateFlow(AgentStatus())
    /** The same shape the local agent reports, so the screens show the computer's work the same way. */
    val status: StateFlow<AgentStatus> = _status
    /** Every brain's last answer to /v1/health (null = not answering), for Settings > Linked devices. */
    private val _health = MutableStateFlow<Map<String, Health?>>(emptyMap())
    val health: StateFlow<Map<String, Health?>> = _health

    /**
     * The computer's helper and project agent cards (RPC helpers.cards, event helpers.cards): the brain is the one
     * source; the phone keeps only its newest list. Null while the computer does not publish them (an older build).
     */
    private val _cards = MutableStateFlow<List<LiveCard>?>(null)
    val cards: StateFlow<List<LiveCard>?> = _cards
    @Volatile private var cardsSeq = -1L
    /** The computer's newest list as it sent it; [cards] is this less what he swiped away. */
    @Volatile private var cardsRaw: List<LiveCard>? = null
    /** Cards he swiped away (row id -> when), so they leave at once and stay gone until they move again. */
    private val swiped = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The cards were last heard from the computer at this time; with no link for STALE_CARDS_MS they are dropped. */
    @Volatile private var cardsStaleJob: kotlinx.coroutines.Job? = null

    private fun publishCards(list: List<LiveCard>?) {
        // One rule for the whole app (LiveCards.reconcile): the computer's newest list wins outright, and a card whose
        // brain is not answering is never counted as working.
        val live = rpc?.isOpen == true
        // The card list IS the truth about what is working on that computer: a helper row in the phone's own copy that
        // the list does not name is not working (HelperLive). No list at all: the rule falls back to the heartbeat.
        if (list == null) HelperLive.cardsUnknown() else HelperLive.cardsSeen(list.map { c -> c.row })
        val next = LiveCards.reconcile(cardsRaw, list, live)
        cardsRaw = next
        // A swipe is forgotten once the computer no longer lists that card.
        if (next != null) swiped.keys.retainAll(next.map { it.row }.toSet())
        _cards.value = next?.let { LiveCards.visible(it, swiped) }
    }

    @Volatile private var rpc: RpcClient? = null

    // ---- data use (0.14.11): small reads on mobile data, deltas on reconnect, nothing re-pulled per chat nudge ----------
    // The computer (0.2.90 and later) understands device.prefs, data.since, data.page and list limits. An older one does
    // not: then the phone reads as before (bounded by that computer), but still never reloads on a chat nudge.
    @Volatile private var protocolV2 = false
    /** On a metered network (mobile data): only the newest messages and open cards up front, no media, no card stream. */
    @Volatile var metered = false
        private set
    @Volatile private var helpersOpen = false
    private var syncJob: Job? = null
    /** Which change-log number this phone may write down for the computer it talks to (SyncSeq.kt). */
    private val seqLedger = SeqLedger()
    private val strikes = ApplyStrikes()
    /** One number per connection: a change still queued from a socket that was replaced moves no number of the new one. */
    @Volatile private var ledgerEpoch = 0
    @Volatile private var ledgerPick: Pick? = null
    /** The newest message the phone held when this connection opened: a fresh read must join up with it (ResetFill). */
    @Volatile private var heldAtOpen: Long? = null
    /** Live changes, applied one at a time in the order the socket brought them (each with its connection's number). */
    private val changes = Channel<Pair<Int, JSONObject>>(Channel.UNLIMITED)
    private val changeLoop: Job by lazy { scope.launch { for ((epoch, p) in changes) applyLive(epoch, p) } }
    private var quietJob: Job? = null
    private var retryCatchUpJob: Job? = null
    private val loadedKinds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val _earlierMore = MutableStateFlow(false)
    /** Older messages are on the computer: the chat offers Load earlier. */
    val earlierMore: StateFlow<Boolean> = _earlierMore
    private val _earlierLoading = MutableStateFlow(false)
    val earlierLoading: StateFlow<Boolean> = _earlierLoading
    private val cm: ConnectivityManager? by lazy { app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }
    /** The network in use now, and the one the open socket was made on (11 Nov 2026: a regained Wi-Fi replaces a socket that has not noticed it died). */
    @Volatile private var activeNetwork: Network? = null
    @Volatile private var socketNetwork: Network? = null
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { activeNetwork = network; networkChanged() }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { activeNetwork = network; networkChanged() }
        override fun onLost(network: Network) { if (activeNetwork == network) activeNetwork = null; networkChanged() }
    }
    /** Screen on and unlocked: a link that is down is tried at once, not at the end of a wait. */
    private val screenCb = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent) {
            if (rpc?.isOpen != true && _state.value !is LinkState.Paused) { android.util.Log.i("RemoteLink", "screen on: trying the link now"); retry() }
        }
    }
    /** Jobs the computer has on this phone right now: the link is kept up, and the Wi-Fi and wake locks are held, while any runs. */
    private val jobsRunning = java.util.concurrent.atomic.AtomicInteger()
    private val jobLocks by lazy { JobLocks(app) }
    fun jobStarted(): InFlight.Lease {
        val lease = inFlight.acquire()
        jobsRunning.incrementAndGet()
        return try { pauseJob?.cancel(); jobLocks.acquire(); lease } catch (e: Exception) { jobEnded(lease); throw e }
    }
    fun jobEnded(lease: InFlight.Lease) {
        if (lease.release()) { jobLocks.release(); jobsRunning.updateAndGet { maxOf(0, it - 1) } }
    }
    private fun mayPause() = mayPauseLink(foreground, turnRunning, jobsRunning.get(), metered)
    private fun readMetered(): Boolean = runCatching { cm?.isActiveNetworkMetered ?: false }.getOrDefault(false)
    @Volatile private var current: Pick? = null
    @Volatile private var turnRunning = false
    /**
     * Issue #15: the newest thing the agent had said when this turn started, so only the turn's own words are announced.
     * -1 until a turn was seen starting: a turn's end heard with no start (just linked) rings only rows that arrived.
     */
    @Volatile private var replyAfterId = -1L
    /** The last finished turn's telling, so a test can wait for it. */
    internal var telling: Job? = null
    @Volatile private var foreground = true
    @Volatile private var holdingWork = false
    private var loop: Job? = null
    private var pauseJob: Job? = null
    private var lastFacts: String = ""
    val commands by lazy { DeviceCommands(app, this) }

    // ---- connecting and failover ------------------------------------------------------------
    // One WebSocket per link carries every call and event; the health checks reuse pooled connections.
    // 22 Oct 2026: a socket still opening used to count as "not ok", so the next check replaced it, and closing the
    // old one kicked the next check at once. The check always beat the TLS handshake, so the phone opened about 15
    // new connections a second, forever, and never connected. Now a socket that is opening is left alone, a
    // replaced socket is detached before it is closed (no kick), and failures wait 1, 2, 4 ... 30 s.

    @Volatile private var failures = 0
    @Volatile private var nextTryAt = 0L
    @Volatile private var connectStartedAt = 0L
    private val trusts = ConcurrentHashMap<String, Pinning.PinnedTrust>()
    /** Brains that left a message unanswered, until when they are passed over. */
    private val notAnswering = ConcurrentHashMap<String, Long>()
    /** Messages on their way to a brain now. */
    private val chooseMutex = Mutex()
    val inFlight = InFlight()
    private var lastPreferredProbe = 0L
    private fun busy() = turnRunning || inFlight.isBusy
    private fun shouldRecheck() = !busy() && BrainChooser.hasPreferred(link.brains, current?.brain?.id)
    private val statusCache = NodeStatusCache()
    private val pendingSends = java.util.concurrent.atomic.AtomicInteger()
    /** The brain the chat was last told is standing in, so it says so once. */
    @Volatile private var standIn: String? = null

    // Below every field start() uses: the network callback can come before the constructor is done, and it starts the link.
    init {
        metered = readMetered()
        runCatching { cm?.registerDefaultNetworkCallback(netCb) }
        runCatching {
            val f = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON).apply { addAction(android.content.Intent.ACTION_USER_PRESENT) }
            app.registerReceiver(screenCb, f)
        }
    }

    fun start() {
        if (loop?.isActive == true) return
        _state.value = if (current != null && rpc?.isOpen == true) _state.value else LinkState.Connecting
        loop = scope.launch {
            while (true) {
                // Backing off: a kick (a failed call, the socket dropping) does not cut the wait short; Retry does.
                val wait = nextTryAt - System.currentTimeMillis()
                if (wait > 0) { withTimeoutOrNull(wait) { kick.receive() }; continue }
                // An open socket is its own health check: on mobile data nothing else is asked (each check is a new TLS
                // handshake and a request). Off mobile data an open link is looked at once a minute, not every 15 s.
                val open = rpc?.isOpen == true && current != null
                val prefer = shouldRecheck()
                if (!(open && metered) || prefer) runCatching { probeAndMove(prefer) }
                withTimeoutOrNull(if (open) (if (metered) 300_000L else 60_000L) else 15_000L) { kick.receive() }
            }
        }
    }

    /** Check every brain now (Retry, coming back on screen). */
    fun retry() {
        if (_state.value is LinkState.NoAgents || _state.value is LinkState.Retrying) _state.value = LinkState.Connecting
        nextTryAt = 0
        kick.trySend(Unit); start()
    }

    private fun clientFor(fp: String): OkHttpClient = clients.getOrPut(fp) {
        Pinning.client(sharedHttp, trusts.getOrPut(fp) { Pinning.PinnedTrust({ listOf(fp) }) })
    }

    /** The open socket goes without telling the loop (it is being replaced or the link is pausing). */
    private fun detach() {
        val old = rpc
        rpc = null
        old?.close()
    }

    /** A socket still opening from before (the app was away, or on another network) is not waited for: it goes, now. */
    private fun dropOpening(why: String) {
        val r = rpc ?: return
        if (r.isOpen) return
        android.util.Log.i("RemoteLink", "still opening ${current?.url} after ${System.currentTimeMillis() - connectStartedAt} ms: dropped, $why")
        detach(); current = null
    }

    private fun nameOf(pick: Pick?): String = (pick?.brain?.name ?: link.nodeName).ifBlank { "your computer" }

    /** Words a person can act on, for the strip and Settings. */
    internal fun reasonFor(problem: LinkProblem, name: String): String = linkReason(problem, name)

    private suspend fun probeAndMove(recheckPreferred: Boolean = false) = chooseMutex.withLock { probeAndMoveUnlocked(recheckPreferred) }

    private suspend fun probeAndMoveUnlocked(recheckPreferred: Boolean) {
        val nowProbe = android.os.SystemClock.elapsedRealtime()
        if (recheckPreferred && metered && rpc?.isOpen == true) {
            if (nowProbe - lastPreferredProbe < 60_000L && lastPreferredProbe != 0L) return
            lastPreferredProbe = nowProbe
        }
        val brains = if (recheckPreferred && metered && rpc?.isOpen == true) {
            BrainChooser.ordered(link.brains).takeWhile { it.id != current?.brain?.id }
        } else link.brains
        val seen = HashMap<String, Health?>()
        val now = System.currentTimeMillis()
        val skip = notAnswering.filterValues { it > now }.keys.toSet()
        val top = BrainChooser.ordered(brains).firstOrNull()?.id
        val best = BrainChooser.firstReady(brains, skip) { b, u ->
            // The first brain answers fast or not at all. One further down may be a loaded server behind a relay:
            // give it longer, it is the one that answers when the first is gone.
            val h = RemoteApi(clientFor(b.fp)).health(u, if (b.id == top) 3_000 else 6_000)
            synchronized(seen) { if (h != null || !seen.containsKey(b.id)) seen[b.id] = h }
            // A brain that answered its health check is a device that is there (HelperLive hides a helper whose computer is gone).
            h?.let { HelperLive.heardFrom(b.id, b.name) }
            h != null && h.ready && (h.meshId.isBlank() || link.meshId.isBlank() || h.meshId == link.meshId)
        }
        if (metered) _health.value = _health.value + synchronized(seen) { HashMap(seen) }
        // Brains after the chosen one were not asked this round: ask them too, so Settings shows every brain's state,
        // beside the move and not before it.
        if (!metered) scope.launch {
            val all = synchronized(seen) { HashMap(seen) }
            for (b in brains) if (!all.containsKey(b.id)) all[b.id] = (if (b.id in skip) null else b.urls.firstNotNullOfOrNull { u -> RemoteApi(clientFor(b.fp)).health(u, 2_000) })
                ?.also { HelperLive.heardFrom(b.id, b.name) }
            _health.value = all
        }
        val cur = current
        val r = rpc
        val curSeen = cur?.let { c -> synchronized(seen) { seen[c.brain.id] } }
        // A socket that is still opening is left to finish (it gets CONNECT_GRACE_MS); replacing it is what stormed.
        if (r != null && !r.isOpen && System.currentTimeMillis() - connectStartedAt < CONNECT_GRACE_MS) return
        // An open socket is the best sign the brain is there: one missed health check does not drop it, a brain
        // that says it is not ready does.
        inFlight.guarded {
            val active = busy()
            // Health can turn unready while a command is waiting for its approval.
            // Preserve a live origin socket until its work finishes.
            val curOk = cur != null && r?.isOpen == true && (inFlight.isBusy || curSeen?.ready != false)
            when (val m = BrainChooser.decide(link.brains, cur, curOk, best, active)) {
                is BrainChooser.Move.To -> connectTo(m.pick)
                BrainChooser.Move.NoneAvailable -> {
                    detach(); current = null
                    val certChanged = brains.firstOrNull { trusts[it.fp]?.refused == true }
                    _state.value = when {
                        certChanged != null -> LinkState.NoAgents(reasonFor(LinkProblem.CertChanged, certChanged.name.ifBlank { nameOf(null) }), rescan = true)
                        brains.size <= 1 -> LinkState.NoAgents(reasonFor(LinkProblem.Unreachable, brains.firstOrNull()?.name?.ifBlank { null } ?: nameOf(null)))
                        // A message on its way: he hears that it is safe, and that the computers are the problem (an overloaded server is one).
                        pendingSends.get() > 0 -> LinkState.NoAgents("None of your computers are answering right now. Still trying; your message is safe.")
                        else -> LinkState.NoAgents("None of your computers answered. Are the Agent apps open there, with Devices on, on the same network?")
                    }
                    _status.value = AgentStatus()
                }
                BrainChooser.Move.Stay -> {}
            }
        }
    }

    /** A brain that didn't answer a message: left now, and not tried again for a little while. */
    private fun leaveUnanswering() {
        val cur = current ?: return
        notAnswering[cur.brain.id] = System.currentTimeMillis() + SendFlow.SKIP_MS
        android.util.Log.i("RemoteLink", "leaving ${cur.url}: no word back on a message")
        detach(); current = null
        nextTryAt = 0
        _state.value = LinkState.Connecting
        kick.trySend(Unit)
    }

    private fun connectTo(pick: Pick) {
        detach()
        current = pick
        // A new connection (maybe another brain) numbers its lists afresh.
        cardsSeq = -1L
        cardsStaleJob?.cancel(); cardsStaleJob = null
        if (_state.value !is LinkState.Retrying && _state.value !is LinkState.NoAgents) _state.value = LinkState.Connecting
        connectStartedAt = System.currentTimeMillis()
        socketNetwork = activeNetwork ?: runCatching { cm?.activeNetwork }.getOrNull()
        val c = RpcClient(clientFor(pick.brain.fp), pick.url, link.pass, ::hello, object : RpcClient.Listener {
            override fun onOpen(rpc: RpcClient) {
                if (this@RemoteSession.rpc !== rpc) return
                _state.value = LinkState.Connected(pick.brain, pick.url)
                App.graph(app).whatsAppBridge.flush()
                // The numbers of this computer start from what was kept for it; nothing this socket brings moves them
                // until the catch-up says how far it read (SeqLedger).
                ledgerEpoch++; ledgerPick = pick
                seqLedger.restart(loadSeq(pick)); seqLedger.beginSync()
                heldAtOpen = runCatching { heldNewestAt() }.getOrNull()
                syncJob?.cancel()
                syncJob = scope.launch {
                    connectSync(pick); runCatching { readRunState() }; pushDictations()
                    // Replies that came in the catch-up ring now (a reply wake, or the phone back after a while).
                    if (!turnRunning) scheduleRing(0)
                    // Messages still in the outbox go again, with their own send ids (Outbox.kt).
                    resendOutbox()
                }
                // Answers to the computer's commands that a drop kept from arriving go now.
                scope.launch { runCatching { commands.resendUndelivered() } }
            }
            override fun onEvent(rpc: RpcClient, name: String, payload: Any?) {
                inFlight.guarded { if (this@RemoteSession.rpc === rpc) onEvent(name, payload) }
            }
            override fun onClosed(rpc: RpcClient, why: String, opened: Boolean, problem: LinkProblem) {
                if (this@RemoteSession.rpc !== rpc) return
                this@RemoteSession.rpc = null
                // Cards from a computer the phone no longer hears are not shown for ever: with no link back within
                // STALE_CARDS_MS they go, and the next link brings the list as it is then.
                cardsStaleJob?.cancel()
                cardsStaleJob = scope.launch {
                    kotlinx.coroutines.delay(STALE_CARDS_MS)
                    if (this@RemoteSession.rpc == null && _cards.value != null) publishCards(emptyList())
                }
                val now = System.currentTimeMillis()
                // A link that stayed up a while was fine: try again at once. One that failed or fell over waits longer each time.
                failures = if (opened && now - rpc.openedAt >= STABLE_MS) 0 else failures + 1
                val name = nameOf(pick)
                android.util.Log.i("RemoteLink", "link to ${pick.url} ended: $why ($problem, opened=$opened, failures=$failures)")
                if (problem == LinkProblem.Unpaired || problem == LinkProblem.CertChanged) {
                    // Only linking again fixes these: say so, and look again only now and then.
                    current = null
                    nextTryAt = now + MAX_BACKOFF_MS
                    _state.value = LinkState.NoAgents(reasonFor(problem, name), rescan = true)
                    _status.value = AgentStatus()
                    return
                }
                nextTryAt = now + backoffMs(failures)
                if (foreground || holdingWork) {
                    _state.value = if (failures == 0) LinkState.Connecting else LinkState.Retrying(reasonFor(problem, name), nextTryAt)
                    kick.trySend(Unit)
                }
            }
        })
        rpc = c
        c.connect()
    }

    /** The brain list can change on the computer (a new brain, a new order): take it from GET /v1/devices. */
    private suspend fun refreshBrains(pick: Pick) {
        val fresh = RemoteApi(clientFor(pick.brain.fp)).brains(pick.url, link.pass) ?: return
        if (fresh.isEmpty()) return
        // The name he sees is the computer that answers first now, not the one this phone first scanned.
        val name = BrainChooser.ordered(fresh).first().name.ifBlank { link.nodeName }
        if (fresh.toSet() == link.brains.toSet() && name == link.nodeName) return
        link = link.copy(brains = fresh, nodeName = name)
        RemoteHub.save(app, link)
    }

    private suspend fun readRunState() {
        val v = call("chat.state", listOf()) as? JSONObject ?: return
        turnRunning = v.optBoolean("running"); publishStatus()
    }

    /** The cards as they are now on the computer (on connect, after a failover, after the app reopens). */
    suspend fun loadCards() {
        val v = try { call("helpers.cards", listOf(), 20_000) } catch (e: RpcException) {
            // An older computer has no cards to give: the chat keeps showing its helper rows as before.
            if (e.message.orEmpty().contains("not available")) publishCards(null)
            return
        }
        val (seq, list) = LiveCards.parse(v as? JSONObject) ?: return
        cardsSeq = seq; publishCards(list)
    }

    private fun onCards(payload: Any?) {
        val (seq, list) = LiveCards.parse(payload as? JSONObject) ?: return
        if (seq <= cardsSeq) return
        cardsSeq = seq; publishCards(list)
    }

    /**
     * A swipe on a card (the desktop X): it leaves the list at once; the computer stops it if it still works and
     * takes it off every device (helpers.dismiss). A computer too old for that stops a working card as before.
     */
    fun dismissCard(c: LiveCard) {
        swiped[c.row] = maxOf(System.currentTimeMillis(), c.movedAt)
        publishCards(cardsRaw)
        scope.launch {
            val done = runCatching { call("helpers.dismiss", listOf(c.id), 20_000) == true }
            done.onFailure { e ->
                if (e.message.orEmpty().contains("not available")) {
                    if (c.working && !c.waiting) runCatching { if (c.isProject) call("chat.stop", listOf(c.projectChat)) else call("helpers.stop", listOf(c.id)) }
                } else notice("Couldn't close ${c.label} on ${brainName()}: ${e.message}")
            }
        }
    }

    /** Is a brain answering this phone right now? A card with no brain behind it is not working (30 Oct 2026). */
    fun brainAlive(): Boolean = rpc?.isOpen == true

    /** The card as the phone's helper card draws it. */
    fun cardView(c: LiveCard) = LiveCards.view(c, ids)

    /** Stop from a card: a project agent's card stops its project chat; a helper's stops that helper. */
    fun stopCard(c: LiveCard) {
        scope.launch {
            runCatching { if (c.isProject) call("chat.stop", listOf(c.projectChat)) else call("helpers.stop", listOf(c.id)) }
                .onFailure { notice("Couldn't stop ${c.label} on ${brainName()}: ${it.message}") }
        }
    }

    // ---- what the phone says about itself ---------------------------------------------------

    fun facts(): DeviceFacts = phoneFacts(app)

    private fun hello(): JSONObject {
        val f = facts().toJson()
        lastFacts = f.toString()
        return JSONObject().put("device", f).put("tools", DeviceTools.catalogue(app))
    }

    /** The tools it lends changed (a switch in Settings): say hello again with the new list. */
    fun factsChangedForce() { rpc?.sendHello() }

    /** On rotation or a new window size: say hello again so replies fit the screen. */
    fun factsMaybeChanged() {
        val f = facts().toJson().toString()
        if (f != lastFacts) { lastFacts = f; rpc?.sendHello() }
    }

    // ---- the app being on screen or not -------------------------------------------------------

    fun onForeground() {
        val wasAway = !foreground
        foreground = true
        pauseJob?.cancel(); pauseJob = null
        // Back on screen: the working list and the Home count are re-read, so nothing that ended meanwhile is still shown.
        if (rpc?.isOpen == true) scope.launch { runCatching { loadCards() } }
        // Back on screen: any helper row that ended (or stopped working) while the phone was away is put right now (HelperLive).
        scope.launch { runCatching { reconcileHelpers() } }
        if (_state.value is LinkState.Paused) _state.value = LinkState.Connecting
        // Back on screen: try now rather than at the end of a wait, or behind an attempt from before he left.
        if (wasAway) dropOpening("the app was opened")
        if (rpc == null || nextTryAt > System.currentTimeMillis() && rpc?.isOpen != true) retry()
        start(); factsMaybeChanged()
    }

    /** Off screen: keep the socket only while the computer is working on a reply, never otherwise (battery). */
    fun onBackground() {
        foreground = false
        pauseJob?.cancel()
        pauseJob = scope.launch {
            delay(30_000)
            // Only on mobile data with nothing asked of the phone: on Wi-Fi the link stays, so the computer can always reach it.
            if (mayPause()) pause()
        }
        if (turnRunning) hold(true)
    }

    private fun pause() {
        loop?.cancel(); loop = null
        detach(); current = null
        _state.value = LinkState.Paused
        hold(false)
    }

    private fun hold(on: Boolean) {
        if (on == holdingWork) return
        holdingWork = on
        val phone = App.graph(app).phone
        if (on) phone.workStarted() else phone.workFinished()
    }

    fun close() {
        runCatching { cm?.unregisterNetworkCallback(netCb) }
        runCatching { app.unregisterReceiver(screenCb) }
        hold(false)
        detach()
        scope.cancel()
    }

    // ---- calls --------------------------------------------------------------------------------

    suspend fun call(method: String, args: List<Any?>, timeoutMs: Long = 30_000): Any? = inFlight.during {
        val r = rpc ?: run { kick.trySend(Unit); throw RpcException("Not connected to a computer right now.") }
        try {
            val out = r.call(method, args, timeoutMs)
            current?.brain?.let { b -> HelperLive.heardFrom(b.id, b.name) }
            out
        } catch (e: RpcException) {
            if (!r.isOpen) kick.trySend(Unit)
            throw e
        }
    }

    /** Never a machine name in errors and status: which computer answers lives in Settings > Linked devices. Only a stand-in says its name, once. */
    internal fun brainName(): String = "your computer"

    /** The chat line the same trouble keeps writing, and the row it is in, so a repeat folds in instead of piling up. */
    private val noticeLine = NoticeLine()
    private val noticeMutex = Mutex()
    private var noticeRow = 0L

    /**
     * A line in the chat when something the person did couldn't reach the computer. The same words again go into the
     * line already there, with a count (27 Nov 2026: a full computer turned the chat into a wall of identical errors).
     */
    private fun notice(text: String) = scope.launch {
        noticeMutex.withLock {
            val folded = noticeLine.lineFor(text)
            if (folded != null) {
                val row = db.chat().get(noticeRow)
                if (row != null) {
                    db.chat().update(row.copy(text = folded))
                    return@withLock
                }
            }
            noticeRow = ids.local("phone-notice-" + System.nanoTime(), System.currentTimeMillis())
            db.chat().insert(ChatItem(id = noticeRow, kind = "notice", text = folded ?: text))
        }
    }

    /**
     * A message on its way, to whichever brain will take it: see [SendFlow]. Returns once a brain holds it, which on a
     * computer before 0.2.115 (the old chat.send) means once its turn has ended, as it always did.
     */
    private suspend fun deliver(words: String, images: List<String>, chat: String? = null, replyIn: String? = null, files: List<String> = emptyList(), queued: Outbox.Entry? = null, copy: SentCopy? = null) {
        val main = chat == null && replyIn == null
        // The turn this message starts: what the chat already holds is not its reply. Marked here, because the turn reads
        // as running from this moment and the computer's run_started no longer moves the line (it did only when idle),
        // so the notification read the turn before's words (8 Dec 2026 audit).
        val marker = if (main && !turnRunning) newestAgentRowId() else null
        // Only selection and reservation are serialized. A send waiting for an absent brain
        // cannot hold another chat behind it.
        val lease = chooseMutex.withLock {
            if (shouldRecheck()) probeAndMoveUnlocked(true)
            inFlight.guarded {
                pendingSends.incrementAndGet()
                if (main) { if (!turnRunning && marker != null) replyAfterId = marker; turnRunning = true; publishStatus() }
                inFlight.acquire()
            }
        }
        try { deliverNow(words, images, chat, replyIn, files, queued, copy) } finally { pendingSends.decrementAndGet(); lease.close() }
    }

    private suspend fun deliverNow(words: String, images: List<String>, chat: String?, replyIn: String?, files: List<String> = emptyList(), queued: Outbox.Entry? = null, copy: SentCopy? = null) {
        // A message from the outbox goes with the send id it was given when he sent it: the computer ignores one it has.
        val sendId = queued?.sendId ?: java.util.UUID.randomUUID().toString()
        val sentAt = queued?.sentAt ?: System.currentTimeMillis()
        // Instant send: a dictated message goes with its live caption; its whole take was uploaded beside it (voice/Takes.kt)
        // and the computer replaces the message in place and holds the agent's turn for the clean text.
        val takeId = queued?.takeId ?: kotlin.coroutines.coroutineContext[com.past9.phoneaos.voice.TakeContext]?.id
        // A voice message (voice/VoiceMessage.kt): the computer keeps the recording beside the row and shows it as his audio.
        val voice = if (queued != null) queued.voice else kotlin.coroutines.coroutineContext[com.past9.phoneaos.voice.TakeContext]?.voice == true
        if (queued == null && takeId != null) runCatching { com.past9.phoneaos.voice.Takes.of(app).submit(takeId, chat) }
        var attachments = JSONArray()
        var uploadedTo: String? = null
        var audioSocket: Any? = null
        // The same pictures and files go up once per brain, however many times the send has to be tried.
        val uploadKey = (images + files).joinToString("|")
        SendFlow(
            linkUp = { ms -> awaitLink(ms); rpc?.isOpen == true },
            prepare = {
                val here = (current?.brain?.id ?: "") + "#" + uploadKey
                // One of his messages sent on to another chat: the chat is looked up on this computer first (it may have
                // been deleted since he tapped), and a file this computer already has does not go up again.
                if (copy != null && uploadedTo != here) { readyChat(copy); attachments = filesOf(copy); uploadedTo = here }
                if ((images.isNotEmpty() || files.isNotEmpty()) && uploadedTo != here) {
                    attachments = uploadEvery(images, files); uploadedTo = here
                }
                val socket = rpc
                if (takeId != null && socket != null && audioSocket !== socket) {
                    com.past9.phoneaos.voice.Takes.ensureOn(app, this, takeId, chat)
                    if (rpc === socket) audioSocket = socket
                }
            },
            attempt = { fresh ->
                if (takeId != null && (audioSocket == null || audioSocket !== rpc)) throw RpcException(SendFlow.NOT_HANDED_OVER)
                val body = JSONObject().put("sendId", sendId).put("sentAt", sentAt).put("fresh", fresh).put("text", words).put("attachments", attachments)
                if (chat != null) body.put("chat", chat)
                if (replyIn != null) body.put("replyIn", replyIn)
                if (takeId != null) body.put("dictation", com.past9.phoneaos.voice.VoiceMessage.dictation(takeId, words, voice))
                call("chat.sendOnce", listOf(body), SendFlow.ACK_WAIT_MS + 1_000) as? JSONObject
            },
            socketOpen = { rpc?.isOpen == true },
            leave = ::leaveUnanswering,
            legacy = { takeId == null && handOver(words, attachments, chat, replyIn) },
        ).run()
        sayWhoIsStandingIn()
    }

    /**
     * The old chat.send (a computer before 0.2.116), put on the wire once and NOT waited for: that call answers only
     * when the whole turn has ended, and waiting for it is what kept his words in the box and the Send button spinning
     * for minutes (30 Oct 2026). True: the frame went out, so this brain has the message.
     */
    private fun handOver(words: String, attachments: JSONArray, chat: String?, replyIn: String?): Boolean {
        val args: List<Any?> = when {
            replyIn != null -> Mentions.replyArgs(chat.orEmpty(), words, attachments)
            chat != null -> listOf(words, attachments, chat)
            attachments.length() > 0 -> listOf(words, attachments)
            else -> listOf(words)
        }
        val r = rpc ?: return false
        return r.cast("chat.send", args)
    }

    /** He is on a brain further down because the first isn't answering: the chat says so, once. */
    private fun sayWhoIsStandingIn() {
        val cur = current?.brain ?: return
        val top = BrainChooser.ordered(link.brains).firstOrNull()
        if (top == null || cur.id == top.id) { standIn = null; return }
        if (standIn == cur.id) return
        standIn = cur.id
        notice("Answered by ${cur.name.ifBlank { "your server" }}, your PC isn't responding")
    }

    /** The link may be between two sockets (the app just came back, the network moved): give it a moment. */
    private suspend fun awaitLink(ms: Long = 20_000) {
        if (rpc?.isOpen == true) return
        retry()
        withTimeoutOrNull(ms) { while (rpc?.isOpen != true) kotlinx.coroutines.delay(250) }
    }

    override suspend fun sendAccepted(text: String, images: List<String>) = sendAccepted(text, images, emptyList())

    /**
     * His message to the main chat. It is in the outbox (the phone's database) before this returns, so it is safe: the
     * box can clear, and it goes to a computer from there, again after a restart if Android stops the app first. The
     * bubble says Sending while it is on its way, and Not sent with tap-to-retry if no computer took it.
     */
    override suspend fun sendAccepted(text: String, images: List<String>, files: List<String>) {
        val take = kotlin.coroutines.coroutineContext[com.past9.phoneaos.voice.TakeContext]
        // A voice message is its recording: it goes even when nothing was heard live (the text comes from the one pass).
        val voice = take?.voice == true
        // His words as they are: photos or files with no words go out with empty text.
        val clean = Outgoing.words(text, images, files) ?: if (voice) "" else return
        // Instant send: the whole take goes up beside the message (voice/Takes.kt); the outbox keeps its id for a resend.
        val takeId = take?.id
        if (takeId != null) runCatching { com.past9.phoneaos.voice.Takes.of(app).submit(takeId, null) }
        val row = queueMain(clean, images, files, takeId, voice)
        scope.launch { sendQueued(row) }
    }

    /** Into the outbox: the echo row on screen at once, carrying all it needs to be sent again. */
    private suspend fun queueMain(words: String, images: List<String>, files: List<String>, takeId: String?, voice: Boolean = false): Long {
        val sendId = java.util.UUID.randomUUID().toString()
        // Picker and camera cache files can disappear while offline or after a restart. Keep a private durable copy.
        val kept = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val dir = File(app.filesDir, "sent-attachments/$sendId").apply { mkdirs() }
            (images + files).mapIndexed { index, path ->
                val source = File(path)
                if (!source.isFile) throw java.io.IOException("${source.name} is no longer on this phone.")
                val target = File(File(dir, index.toString()).apply { mkdirs() }, source.name)
                source.copyTo(target, overwrite = true)
                target.absolutePath
            }
        }
        val echo = Outbox.echo(sendId, words, System.currentTimeMillis(), kept.take(images.size), kept.drop(images.size), takeId, ids, voice)
        putChat(echo)
        return echo.id
    }

    /** Send ids being sent right now, so a reconnect does not start a second send of the same message beside the first. */
    private val outboxBusy: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val outboxLock = Mutex()

    /** Send the outbox entry in row [rowId] until a computer has it; if none did in time, the bubble says Not sent. */
    private suspend fun sendQueued(rowId: Long) {
        val entry = db.chat().get(rowId)?.let { Outbox.entry(it.meta) } ?: return
        if (!outboxBusy.add(entry.sendId)) return
        try {
            deliver(entry.text, entry.images, null, null, entry.files, entry)
            outboxMark(rowId, entry.sendId) { Outbox.delivered(it) }
            runCatching { readRunState() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            turnRunning = false; publishStatus()
            android.util.Log.w("RemoteLink", "message ${entry.sendId.take(8)} not sent: ${e.message}")
            outboxMark(rowId, entry.sendId) { Outbox.failed(it, e.message.orEmpty()) }
        } finally { outboxBusy.remove(entry.sendId) }
    }

    /** Change the outbox entry of a row, only while it is still that entry (the computer's own row may have replaced it). */
    private suspend fun outboxMark(rowId: Long, sendId: String, change: (String) -> String) {
        outboxLock.withLock {
            val row = db.chat().get(rowId) ?: return
            if (Outbox.entry(row.meta)?.sendId != sendId) return
            runCatching { db.chat().update(row.copy(meta = change(row.meta))) }
        }
    }

    /** He tapped a bubble that says Not sent: it goes again, with the same send id. */
    fun retryQueued(rowId: Long) {
        scope.launch {
            val row = db.chat().get(rowId) ?: return@launch
            val entry = Outbox.entry(row.meta) ?: return@launch
            outboxMark(rowId, entry.sendId) { Outbox.retrying(it) }
            sendQueued(rowId)
        }
    }

    private var outboxJob: Job? = null

    /**
     * Everything still in the outbox goes again, oldest first (the app started, a link came up). One that gave up waits
     * for his tap; one older than a day is marked Not sent instead of arriving out of the blue.
     */
    fun resendOutbox() {
        if (outboxJob?.isActive == true) return
        outboxJob = scope.launch {
            val now = System.currentTimeMillis()
            for ((id, meta) in outboxRows()) {
                val e = Outbox.entry(meta) ?: continue
                if (Outbox.resendsByItself(e, now)) runCatching { sendQueued(id) }
                else if (e.failed.isBlank()) outboxMark(id, e.sendId) { Outbox.failed(it, "It waited more than a day for a computer.") }
            }
            resendCopies()
            resendGives()
            // Woken only to send the queue (networkChanged): off screen with no turn running, let go again.
            if (!foreground && !turnRunning && holdingWork) { delay(5_000); if (!foreground && !turnRunning) { if (mayPause()) pause() else hold(false) } }
        }
    }

    /** Messages waiting to leave by themselves (Outbox.resendsByItself). */
    private fun hasQueued(): Boolean {
        val now = System.currentTimeMillis()
        return outboxRows().any { (_, meta) -> Outbox.entry(meta)?.let { Outbox.resendsByItself(it, now) } == true } ||
            sendToStore.state.value.copies.any { it.state == SentCopy.State.WAITING && now - it.at < Outbox.AUTO_RESEND_MS } ||
            giveStore.state.value.all.any { it.state == Giving.State.WAITING && now - it.at < Outbox.AUTO_RESEND_MS }
    }

    /** The rows that are outbox entries, oldest first: (row id, meta). */
    private fun outboxRows(): List<Pair<Long, String>> = runCatching {
        db.query("SELECT id, meta FROM chat_items WHERE meta LIKE '%\"outbox\"%' ORDER BY id", null).use { c ->
            val out = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) out += c.getLong(0) to c.getString(1).orEmpty()
            out
        }
    }.getOrDefault(emptyList())

    /** What the computer lacks of the dictations saved here: words only, never the audio. */
    fun pushDictations() {
        scope.launch { runCatching { com.past9.phoneaos.voice.Dictations.push(app) { p -> call("recordings.fromDevice", listOf(p), 20_000) } } }
    }

    override fun send(text: String, images: List<String>, quiet: Boolean) = send(text, images, emptyList(), quiet)

    override fun send(text: String, images: List<String>, files: List<String>, quiet: Boolean) {
        // His words as they are: photos or files with no words go out with empty text.
        val clean = Outgoing.words(text, images, files) ?: return
        // Through the outbox like every message of his to the main chat (sendQueued reads the real run state after, so a
        // message the computer sent on to a project chat does not leave the chat on "Working", 29 Oct 2026).
        scope.launch { sendQueued(queueMain(clean, images, files, null)) }
    }

    override fun answer(itemId: Long, option: String) {
        // A question from a lent tool (ask_user on this phone for the computer's agent), answered in the chat.
        if (RemoteAsk.answerItem(itemId, option)) {
            scope.launch { db.chat().get(itemId)?.let { db.chat().update(it.copy(meta = JSONObject(it.meta).put("answer", option).toString())) } }
            return
        }
        val rid = ids.remote(itemId) ?: return
        scope.launch {
            val item = db.chat().get(itemId)
            item?.let { db.chat().update(it.copy(meta = JSONObject(it.meta).put("answer", option).apply { remove("decideFailed"); remove("decideNote") }.toString())) }
            runCatching {
                val approval = item?.kind == "approval" || item?.let { runCatching { JSONObject(it.meta).optString("remoteKind") }.getOrNull() } == "approval"
                if (approval) call("chat.decide", listOf(rid, if (isYes(option)) "approve" else "decline"))
                else call("chat.answer", listOf(rid, option))
            }.onFailure { e ->
                // It did not reach the computer: the card waits again with its buttons, and says so (ui/screens/ApprovalCard.kt).
                // Someone else decided this card first: not a failure. The card shows the winning answer and the computer's sentence.
                var conflict = false
                db.chat().get(itemId)?.let { cur ->
                    val m = JSONObject(cur.meta)
                    conflict = com.past9.phoneaos.ui.screens.CardConflict.applyTo(m, e)
                    if (!conflict) m.apply { remove("answer"); put("decideFailed", true) }
                    db.chat().update(cur.copy(meta = m.toString()))
                }
                if (!conflict) notice("Couldn't answer on ${brainName()}: ${e.message}")
            }
        }
    }

    /**
     * The computer asks something (a question or an approval, from its agent, a helper or a project): a notification
     * with the answers as buttons, so he can answer from the shade (system/AnswerReceiver -> runtime.answer -> this
     * session -> chat.answer or chat.decide). Answered anywhere (here, the chat, the computer): the notification goes.
     */
    private fun cardNotice(row: JSONObject, isNew: Boolean) {
        val lid = ids.localOrNull(row.optString("id")) ?: return
        if (!RemoteRows.isOpenCard(row)) {
            runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancel(lid.toInt()) }
            return
        }
        if (!isNew) return
        val item = RemoteRows.chat(row, ids, notes)
        val meta = runCatching { JSONObject(item.meta) }.getOrDefault(JSONObject())
        val approval = meta.optString("remoteKind") == "approval"
        val by = meta.optString("whyBy")
        val title = when {
            approval -> "Approve?"
            by.isNotBlank() -> "$by asks"
            else -> "Your agent asks"
        }
        val body = if (approval) item.text.split("|").getOrElse(1) { item.text } else item.text
        val opts = meta.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        runCatching { App.graph(app).phone.notify(title, body, lid, if (approval) listOf("Approve", "Decline") else opts) }
    }

    /**
     * Dismiss one or more approval/question cards locally AND sync to the paired computer via `chat.dismiss`.
     * Never approves anything: undecided cards are closed with `closedReason = "dismissed"`.
     * Falls back quietly if an older node does not implement `chat.dismiss` yet.
     */
    fun dismissCards(itemIds: List<Long>) {
        if (itemIds.isEmpty()) return
        val now = System.currentTimeMillis()
        scope.launch {
            val rids = mutableListOf<String>()
            for (itemId in itemIds) {
                runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancel(itemId.toInt()) }
                val cur = db.chat().get(itemId)
                if (cur != null) {
                    val updatedMeta = com.past9.phoneaos.ui.screens.CardLifecycle.markDismissed(cur.meta, now)
                    db.chat().update(cur.copy(meta = updatedMeta))
                }
                ids.remote(itemId)?.let { rids += it }
            }
            if (rids.isNotEmpty()) {
                runCatching { call("chat.dismiss", listOf(org.json.JSONArray(rids))) }
            }
        }
    }

    private fun isYes(o: String): Boolean = o.trim().lowercase().let { s -> listOf("approve", "yes", "allow", "ok", "go", "send", "do it", "confirm").any { s.startsWith(it) } }

    override fun stop() { scope.launch { runCatching { call("chat.stop", listOf()) } } }

    override fun stopHelper(id: Long): Boolean {
        val rid = ids.remote(id) ?: return false
        scope.launch {
            val meta = runCatching { JSONObject(db.chat().get(id)?.meta ?: "{}") }.getOrDefault(JSONObject())
            val projectChat = meta.optString("projectChat")
            if (projectChat.isNotBlank()) runCatching { call("chat.stop", listOf(projectChat)) }
            else runCatching { call("helpers.stop", listOf(meta.optString("helper").ifBlank { rid })) }
        }
        return true
    }

    /**
     * Start a new chat on the computer (memory.newChat): it writes the New chat divider, forgets that thread's
     * session so the next turn carries none of the old conversation, and files the old chat to memory in the
     * background (nothing waits on that). The outcome says which kind of failure, if any: a computer too old to know
     * the call and one that cannot be reached need different words, and the phone is cleared either way.
     */
    suspend fun newChat(chat: String = "main"): NewChatOutcome = runCatching {
        call("memory.newChat", listOf(JSONObject().put("chat", chat).put("from", chat)), 20_000)
        reloadSoon()
        NewChatOutcome.STARTED
    }.getOrElse { error -> NewChatOutcome.of(error) }

    override fun dismissHelper(id: Long) {
        scope.launch {
            val row = db.chat().get(id) ?: return@launch
            // Still at work as far as the phone can tell: the swipe stops it on the computer too.
            if (HelperLive.isLive(HelperView(row, emptyList()))) stopHelper(id)
            reapLock.withLock { db.chat().get(id)?.let { cur -> HelperLive.dismissed(cur)?.let { runCatching { db.chat().update(it) } } } }
        }
    }

    // ---- edits made on the phone's screens, written on the computer ------------------------------

    fun upsert(entity: String, row: JSONObject, after: suspend (JSONObject) -> Unit = {}) = scope.launch {
        runCatching { (call("data.upsert", listOf(entity, row)) as? JSONObject)?.let { after(it) } }
            .onFailure { notice("Couldn't save that on ${brainName()}: ${it.message}") }
    }

    fun remove(entity: String, localId: Long) = scope.launch {
        val rid = ids.remote(localId) ?: return@launch
        runCatching { call("data.remove", listOf(entity, rid)) }.onFailure { notice("Couldn't delete that on ${brainName()}: ${it.message}") }
    }

    // ---- the mirror: the computer's rows in this phone's own screens ----------------------------

    private suspend fun list(entity: String): List<JSONObject> {
        val a = call("data.list", listOf(entity), 90_000) as? JSONArray ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
    }

    /** Read everything again (on connect, after a failover, or when the computer says many rows changed). */
    suspend fun reloadAll() {
        // A fresh read tries again any note that failed for a passing reason (the link was down, a timeout).
        noteFailed.entries.removeIf { it.value != NOTE_GONE }
        val goals = list("goal")
        val tasks = list("task")
        val memory = list("memory").filter(RemoteRows::isGeneralMemory)
        val triggers = list("trigger")
        val projects = list("project")
        val allChat = list("chat_item")
        // A New chat on the computer closes the rows before its divider without deleting them, so they come back in
        // data.list. Read the divider first and hide what it closed, exactly as the desktop's own chat does.
        dividerMain = RemoteRows.dividerAt(allChat)
        // The phone keeps the recent part of the main chat; the full history stays on the computer.
        // Plus every card still waiting on him, from any chat and however old: the computer counts those as waiting for
        // you, so Home's Needs you must show them and let him answer (22 Oct 2026: two helper cards were invisible).
        val mainTail = RemoteRows.openMain(allChat).sortedBy { it.optLong("createdAt") }.takeLast(CHAT_ROWS)
        val tailIds = mainTail.map { it.optString("id") }.toSet()
        val chat = (mainTail + allChat.filter { RemoteRows.isOpenCard(it) && it.optString("id") !in tailIds }).sortedBy { it.optLong("createdAt") }
        chat.forEach(::noteBrainRow)
        // Project chats show as helper rows with the project's icon.
        runCatching { (call("chat.states", listOf()) as? JSONArray)?.let { a -> running.clear(); for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optBoolean("running") }?.let { running += it.optString("chat") } } }
        projectOf.clear(); projects.forEach { p -> p.optJSONArray("chats").strings().forEach { c -> projectOf[c] = p } }
        projectRows.clear()
        allChat.forEach { r -> val c = RemoteRows.chatOf(r); if (projectOf.containsKey(c)) projectRows.getOrPut(c) { ArrayList() } += r }
        db.withTransaction {
            replace("goals", goals.map { RemoteRows.goal(it, ids) }.also { rows -> rows.forEach { putGoal(it) } }.map { it.id })
            replace("tasks", tasks.map { RemoteRows.task(it, ids) }.also { rows -> rows.forEach { putTask(it) } }.map { it.id })
            replace("memories", memory.map { RemoteRows.memory(it, ids) }.also { rows -> rows.forEach { putMemory(it) } }.map { it.id })
            replace("triggers", triggers.map { RemoteRows.trigger(it, ids) }.also { rows -> rows.forEach { db.triggers().upsert(it) } }.map { it.id })
            val keep = chat.map { RemoteRows.chat(it, ids, notes) }.onEach { putChat(it) }.map { it.id }.toMutableSet()
            projectRows.keys.forEach { c -> projectRow(c)?.let { putChat(it); keep += it.id } }
            // Questions from lent tools stay; notices the phone wrote itself go at the next full read.
            // ...and his messages still in the outbox: the computer has not got them yet, so it cannot list them.
            replace("chat_items", (keep + RemoteAsk.itemIds() + FileCards.keptLocal(db) + outboxRows().map { it.first }).toList())
        }
        publishStatus()
        chat.forEach { fetchMedia(it) }
        // Rows that came back saying working, whose computer went away since: ended here too (HelperLive).
        runCatching { reapStaleHelpers() }
    }

    private val reapLock = Mutex()

    /**
     * A mirrored helper row that still says working after its computer went away would say so for ever (9 Nov 2026:
     * his Profile page listed 8 helpers that had died days before, "Rebuild: payroll 260 h"). The screens already
     * count with HelperLive; this writes the phone's own copy back as ended, with the reason and when it was last
     * seen, so the chat, the helper sheet and swipe-to-dismiss agree with what he sees. It never argues with
     * replication: a live owner that sends a fresher row replaces this (putChat), and a row that is really moving is
     * left alone. [only] reaps one row (a row that just arrived); null reaps every working row.
     */
    internal suspend fun reapStaleHelpers(only: Long? = null) = reapLock.withLock { reapLocked(only) }

    private suspend fun reapLocked(only: Long?) {
        val rows = if (only == null) db.chat().workingHelperRows()
        else listOfNotNull(db.chat().get(only)).filter { it.kind == "helper" && JSONObject(it.meta).optString("state") == "working" }
        if (rows.isEmpty()) return
        val steps = db.chat().helperSteps().asReversed().filter { JSONObject(it.meta).has("helper") }.groupBy { JSONObject(it.meta).optLong("helper") }
        val plan = HelperLive.reapPlan(rows.map { HelperView(it, steps[it.id].orEmpty()) })
        plan.forEach { r -> runCatching { db.chat().update(r.row.copy(meta = r.meta)) } }
        if (plan.isNotEmpty()) android.util.Log.i("HelperLive", "wrote back ${plan.size} helper row(s) that had stopped working")
    }

    /**
     * The phone's copy of a helper row froze at "working" when the run ended while the phone was away (9 Nov 2026: his
     * Profile page listed "Rebuild: payroll 260 h" although the computer had written done nine days before). A linked
     * device is only sent the recent rows, the helpers working now and the open cards, so an old helper that ended is
     * never in a list again and its end never arrives. On every connect (and whenever the phone comes back on screen)
     * each row the phone holds that still says working is put to the computer that owns it, by id (data.get), and
     * takes its state, its result and when it ended. A row that computer no longer has is marked lost. A computer too
     * old to answer data.get is left to the heartbeat rule.
     */
    internal suspend fun reconcileHelpers() = reapLock.withLock { reconcileLocked() }

    private suspend fun reconcileLocked() {
        val at = System.currentTimeMillis()
        val rows = db.chat().workingHelperRows()
        if (rows.isNotEmpty()) {
            val steps = db.chat().helperSteps().asReversed().filter { JSONObject(it.meta).has("helper") }.groupBy { JSONObject(it.meta).optLong("helper") }
            var wrote = 0
            for (row in rows.take(MAX_HELPER_CHECKS)) {
                val rid = runCatching { JSONObject(row.meta).optString("rid") }.getOrDefault("")
                if (rid.isBlank()) continue // made on this phone: its own runtime knows its state
                val device = try {
                    call("data.get", listOf("chat_item", rid), 10_000) as? JSONObject
                } catch (e: Exception) {
                    continue // an older computer, or the link went: the heartbeat rule still applies
                }
                // The row as the computer has it now, or null when it no longer has it at all.
                val theirs = device?.let { d -> runCatching { JSONObject(d.optString("meta").ifBlank { "{}" }) }.getOrDefault(JSONObject()) }
                val fixed = HelperLive.reconciled(HelperView(row, steps[row.id].orEmpty()), theirs, at) ?: continue
                if (runCatching { db.chat().update(fixed) }.isSuccess) wrote++
            }
            if (wrote > 0) android.util.Log.i("HelperLive", "took the computer's word for $wrote helper row(s) that had ended")
        }
        reapLocked(null)
    }

    /** Delete rows of [table] that the computer no longer has. */
    private fun replace(table: String, keep: List<Long>) {
        val keepSet = keep.toSet()
        val gone = ArrayList<Long>()
        db.query("SELECT id FROM $table", null).use { c -> while (c.moveToNext()) c.getLong(0).let { if (it !in keepSet) gone += it } }
        val w = db.openHelper.writableDatabase
        gone.chunked(400).forEach { part -> w.execSQL("DELETE FROM $table WHERE id IN (${part.joinToString(",")})") }
    }

    private suspend fun putChat(c: ChatItem) {
        val previous = db.chat().get(c.id)
        val row = if (previous == null) c else c.copy(meta = RemoteRows.mergeSentMedia(c.meta, previous.meta))
        if (previous == null) db.chat().insert(row) else db.chat().update(row)
    }
    private suspend fun putMemory(m: MemoryRow) { if (db.memory().get(m.id) == null) db.memory().insert(m) else db.memory().update(m) }
    private suspend fun putGoal(g: com.past9.phoneaos.data.GoalRow) { if (db.tasks().goal(g.id) == null) db.tasks().insertGoal(g) else db.tasks().updateGoal(g) }
    private suspend fun putTask(t: TaskRow) { if (db.tasks().task(t.id) == null) db.tasks().insertTask(t) else db.tasks().updateTask(t) }

    /** When the computer last started a new main chat (its "New chat" divider); 0 when it never has. */
    @Volatile private var dividerMain = 0L

    /**
     * Take off this phone what a newer New chat divider closed. Each row is judged on its own clock (RemoteRows.closedByNewChat):
     * the computer's rows against the divider, the phone's own rows against the moment the phone saw it, so a clock that is
     * off on either side neither deletes his new message nor keeps the old chat.
     */
    private suspend fun closeBeforeDivider(divider: Long, seenAt: Long = System.currentTimeMillis()) = runCatching {
        // A message still waiting in the outbox is never cleared: it has not reached a computer yet (Outbox.kt).
        val gone = ArrayList<Long>()
        var at = Long.MIN_VALUE
        while (true) {
            val page = db.chat().pageAfter(at, 500)
            page.forEach { if (RemoteRows.closedByNewChat(it, divider, seenAt) && !it.meta.contains("\"outbox\"")) gone += it.id }
            at = page.lastOrNull()?.id ?: break
        }
        gone.chunked(400).forEach { part -> db.openHelper.writableDatabase.execSQL("DELETE FROM chat_items WHERE id IN (${part.joinToString(",")})") }
    }
    private var reloadJob: Job? = null
    private fun reloadSoon() { reloadJob?.cancel(); reloadJob = scope.launch { delay(400); runCatching { reloadAll() } } }

    /** One DataChange (desktop ipc.ts): the row as it is now, a deleted id, or reset. */
    suspend fun applyChange(o: JSONObject) {
        if (o.optBoolean("reset")) { if (protocolV2) resyncSoon() else reloadSoon(); return }
        val entity = o.optString("entity")
        val row = o.optJSONObject("row")
        if (o.optBoolean("deleted") || row == null) {
            val rid = o.optString("id").ifBlank { row?.optString("id").orEmpty() }
            val lid = ids.localOrNull(rid) ?: return
            db.withTransaction {
                when (entity) {
                    "chat_item" -> db.openHelper.writableDatabase.execSQL("DELETE FROM chat_items WHERE id = $lid")
                    "memory" -> db.memory().delete(lid)
                    "task" -> db.tasks().deleteTask(lid)
                    "goal" -> db.tasks().deleteGoal(lid)
                    "trigger" -> db.triggers().delete(lid)
                }
            }
            return
        }
        if (row.optString("id").isBlank()) return
        when (entity) {
            "chat_item" -> {
                val c = RemoteRows.chatOf(row)
                val isCard = row.optString("kind") in setOf("question", "approval")
                val newCard = RemoteRows.isOpenCard(row) && ids.localOrNull(row.optString("id")) == null
                // A New chat on the computer: what it closed comes off this phone at once, so the screen empties the
                // moment the person clears the chat (cards still waiting on them stay, as they do everywhere).
                if (c == "main" && RemoteRows.isDivider(row) && row.optLong("createdAt") > dividerMain) {
                    dividerMain = row.optLong("createdAt")
                    closeBeforeDivider(dividerMain)
                }
                // A row from before that divider is history: it is not put back (its open card, if any, still is).
                if (c == "main" && !RemoteRows.isDivider(row) && !RemoteRows.isOpenCard(row) && RemoteRows.closed(row, dividerMain)) return
                // A card from another chat: shown while it waits, and updated (answered) once the phone has it.
                if (c != "main" && (RemoteRows.isOpenCard(row) || (row.optString("kind") in setOf("question", "approval") && ids.localOrNull(row.optString("id")) != null))) {
                    putChat(RemoteRows.chat(row, ids, notes))
                }
                if (c == "main") {
                    noteBrainRow(row)
                    val item = RemoteRows.chat(row, ids, notes, liveFloor(row))
                    putChat(item); fetchMedia(row)
                    // A reply of his agent: it rings from the row itself, once (ReplyRows), whether it came live or in a catch-up.
                    if (ReplyRows.isReply(row) && fresh(row)) replyArrived(ReplyRows.key(row.optString("id"), item.id), item.id)
                }
                else if (projectOf.containsKey(c)) {
                    val list = projectRows.getOrPut(c) { ArrayList() }
                    list.removeAll { it.optString("id") == row.optString("id") }; list += row
                    projectRow(c)?.let { putChat(it) }
                }
                if (isCard) cardNotice(row, newCard)
                // A helper row that arrived saying working: if it is already past the quiet window (or its computer is
                // gone), it is written back as ended here rather than staying "working" for ever (HelperLive).
                if (row.optString("kind") == "helper") {
                    ids.localOrNull(row.optString("id"))?.let { lid -> runCatching { reapStaleHelpers(lid) } }
                }
            }
            "project" -> if (!protocolV2) reloadSoon()
            "memory" -> if (RemoteRows.isGeneralMemory(row)) putMemory(RemoteRows.memory(row, ids)) else ids.localOrNull(row.optString("id"))?.let { db.memory().delete(it) }
            "task" -> putTask(RemoteRows.task(row, ids))
            "goal" -> putGoal(RemoteRows.goal(row, ids))
            "trigger" -> db.triggers().upsert(RemoteRows.trigger(row, ids))
        }
    }

    /**
     * What the computer says about the main chat's turn.
     *
     * Issue #15 (5 Nov 2026): when the computer runs the turn, the phone's own turn never ends, so nothing was posted
     * for the reply and the working notification simply went away with the computer's run. [tellReply] closes that.
     */
    internal fun runEvent(type: String) {
        when (type) {
            "run_started", "thinking" -> {
                // The first word of a turn marks the line: what the chat already holds is not news.
                if (!turnRunning) replyAfterId = newestAgentRowId()
                turnRunning = true; publishStatus()
            }
            "run_finished" -> {
                turnRunning = false; publishStatus()
                // Replies that landed during the turn are rung by tellReply below; any that land later ring as they come.
                telling = scope.launch { runCatching { tellReply() } }
                if (holdingWork && !foreground) scope.launch { delay(5_000); if (!foreground && !turnRunning) { if (mayPause()) pause() else hold(false) } }
                // Between turns: a higher brain that came back takes over now.
                kick.trySend(Unit)
            }
            // "chat_changed" says only that something changed: the rows themselves come as data.changed.
            // Reloading here pulled the whole chat again on every helper step (hundreds of MB an hour).
            "chat_changed" -> {}
        }
    }

    /**
     * A mirrored turn has ended: ring for its reply with the same notification the phone's own turns use, unless the
     * chat is the screen in front of him. The reply rows come on their own stream (data.changed) and can land well
     * after the event that closed the turn: the phone waits for them up to [replyWaitMs] (it gave up after 1.8 s, so a
     * slow reply never rang, 8 Dec 2026 audit). A row that lands even later still rings when it arrives ([replyArrived]).
     */
    internal suspend fun tellReply() {
        val until = System.currentTimeMillis() + replyWaitMs
        while (true) {
            if (ringReplies()) return
            if (System.currentTimeMillis() >= until) return
            delay(500)
        }
    }

    /** How long a finished turn waits for its reply rows. */
    @Volatile internal var replyWaitMs = 20_000L

    /** Replies that came in (live or in a catch-up) and have not rung yet: their key -> the phone's row id. */
    private val arrived = LinkedHashMap<String, Long>()
    private val rung by lazy { RungReplies({ App.graph(app).settings.extra(RUNG_KEY) }, { App.graph(app).settings.setExtra(RUNG_KEY, it) }) }
    private val ringLock = Mutex()
    private var ringJob: Job? = null

    /** A row that is recent enough to be news (not an old row an edit or a backfill brought back). */
    private fun fresh(row: JSONObject): Boolean = row.optLong("createdAt", 0L) >= System.currentTimeMillis() - RemoteRows.LIVE_SKEW_MS

    /** A reply of his agent landed. During a turn it waits for the turn's end; otherwise it rings once the rows settle. */
    private fun replyArrived(key: String, localId: Long) {
        if (rung.has(key)) return
        synchronized(arrived) { arrived[key] = localId }
        if (!turnRunning) scheduleRing(REPLY_SETTLE_MS)
    }

    private fun scheduleRing(afterMs: Long) {
        synchronized(arrived) { if (arrived.isEmpty()) return }
        ringJob?.cancel()
        ringJob = scope.launch { delay(afterMs); runCatching { ringReplies() } }
    }

    /**
     * Ring for the newest reply that has not rung: the rows that arrived, and this turn's own rows (newer than
     * [replyAfterId]). Each counts as told afterwards, so the live path and the catch-up never ring twice for a row.
     * With the chat on screen he is reading them: they count as told and nothing rings. True when there was a reply.
     */
    private suspend fun ringReplies(): Boolean = ringLock.withLock {
        val found = LinkedHashMap<String, Long>()
        synchronized(arrived) { found.putAll(arrived); arrived.clear() }
        turnReplies().forEach { (k, id) -> found.putIfAbsent(k, id) }
        val fresh = found.filterKeys { !rung.has(it) }
        if (fresh.isEmpty()) return@withLock false
        if (ChatOnScreen.showing()) { rung.mark(fresh.keys); return@withLock true }
        for ((_, id) in fresh.entries.sortedByDescending { it.value }) {
            val item = runCatching { db.chat().get(id) }.getOrNull() ?: continue
            if (!ReplyRows.isReply(item.kind, item.text, item.meta)) continue
            // Never for a row flagged background (ui/MainThread.kt; desktop docs/main-chat-audience.md).
            if (!com.past9.phoneaos.ui.MainThread.rings(item.text, item.meta)) continue
            runCatching { App.graph(app).phone.replyPosted(item.text, internal = !answersHim()) }
            rung.mark(fresh.keys)
            return@withLock true
        }
        false
    }

    /** This turn's replies the phone holds: agent rows newer than the turn's line, as (key, row id), newest first. */
    private fun turnReplies(): List<Pair<String, Long>> = if (replyAfterId < 0) emptyList() else runCatching {
        db.query("SELECT id, text, meta FROM chat_items WHERE kind = 'agent' AND id > $replyAfterId ORDER BY id DESC LIMIT 8", null).use { c ->
            val out = ArrayList<Pair<String, Long>>()
            while (c.moveToNext()) {
                val meta = c.getString(2).orEmpty()
                if (!ReplyRows.isReply("agent", c.getString(1).orEmpty(), meta)) continue
                val rid = runCatching { JSONObject(meta).optString("rid") }.getOrDefault("")
                out += ReplyRows.key(rid, c.getLong(0)) to c.getLong(0)
            }
            out
        }
    }.getOrDefault(emptyList())

    /**
     * The always-on wake channel says a reply is waiting (the computer's reply wake, `wakeups.reply` { id, chat, text,
     * at }): bring the link up if it was let go (mobile data, off screen), catch up, and ring from the reply row itself.
     * If the row cannot come over the link in time (no signal for the main link), it rings from the wake's own words,
     * under the row's id, so the row arriving later does not ring again.
     */
    fun replyWake(wake: JSONObject? = null) {
        val rid = wake?.optString("id").orEmpty()
        if (rid.isNotBlank() && rung.has(ReplyRows.key(rid, 0))) return
        android.util.Log.i("RemoteLink", "reply wake: catching up")
        if (rpc?.isOpen == true) scope.launch { runCatching { catchUpNow() }; if (!turnRunning) scheduleRing(0) }
        else retry()
        // Off screen on mobile data the link is let go again once it is idle.
        if (!foreground) { pauseJob?.cancel(); pauseJob = scope.launch { delay(60_000); if (!foreground && mayPause()) pause() } }
        val words = wake?.optString("text").orEmpty()
        if (rid.isNotBlank() && words.isNotBlank()) scope.launch { delay(wakeWait(wake?.optString("chat").orEmpty())); runCatching { ringWake(rid, words) } }
    }

    /** A project chat's reply (he sent a message on to that chat) has no row on the phone to wait for: it rings at once. */
    internal fun wakeWait(chat: String): Long = if (chat.isBlank() || chat == SendToChat.MAIN) REPLY_WAKE_FALLBACK_MS else 0L

    /** A reply wake's row did not ring by itself in time: ring from the row if it is here, else from the wake's words. */
    internal suspend fun ringWake(rid: String, words: String) {
        val key = ReplyRows.key(rid, 0)
        if (rung.has(key)) return
        val held = ids.localOrNull(rid)?.let { db.chat().get(it) }
        // The row is here and a turn is still running on a live link: the turn's end rings it.
        if (held != null && turnRunning && rpc?.isOpen == true) { synchronized(arrived) { arrived[key] = held.id }; return }
        ringLock.withLock {
            if (rung.has(key)) return@withLock
            if (!ChatOnScreen.showing()) runCatching { App.graph(app).phone.replyPosted(held?.text?.takeIf { it.isNotBlank() } ?: words, internal = false) }
            rung.mark(listOf(key))
        }
    }

    /** Has this reply (by the computer's row id) rung already? */
    fun replyRung(rid: String): Boolean = rung.has(ReplyRows.key(rid, 0))

    /**
     * Did he set this turn off? Yes when a message of his own (or his call's hand-off) landed after the agent's last
     * words before the turn. A helper, project chat, routine or card report leaves none.
     */
    private fun answersHim(): Boolean = runCatching {
        db.query("SELECT text, meta FROM chat_items WHERE kind = 'user' AND id > $replyAfterId", null).use { c ->
            var his = false
            while (!his && c.moveToNext()) {
                val from = Sender.of(c.getString(1).orEmpty(), c.getString(0).orEmpty())?.from
                his = from == null || from == "call"
            }
            his
        }
    }.getOrDefault(true)

    /** The newest agent row the phone holds right now: the line this turn's own words will sit above. */
    private fun newestAgentRowId(): Long = runCatching {
        db.query("SELECT MAX(id) FROM chat_items WHERE kind = 'agent'", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
    }.getOrDefault(0L)

    private fun publishStatus() {
        _status.value = AgentStatus(working = turnRunning, label = if (turnRunning) "Working" else "")
    }

    /** Every event the computer sends this phone, for listeners outside the session (mini-apps: data.changed, miniapps.push). */
    val events = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, Any?>>(extraBufferCapacity = 64)

    private fun onEvent(name: String, payload: Any?) {
        events.tryEmit(name to payload)
        when (name) {
            // One at a time, in order (SyncSeq.kt): a change applied in a coroutine of its own could finish after a later
            // one had already written down a higher number.
            EVT_DATA -> (payload as? JSONObject)?.let { p -> changeLoop.start(); changes.trySend(ledgerEpoch to p) }
            EVT_CHAT -> (payload as? JSONObject)?.let { e ->
                val chat = e.optString("chat")
                if (chat.isNotEmpty() && chat != "main") {
                    // A project chat started or finished: its helper row follows.
                    when (e.optString("type")) { "run_started" -> running += chat; "run_finished" -> running -= chat; else -> return }
                    if (projectOf.containsKey(chat)) scope.launch { runCatching { projectRow(chat)?.let { putChat(it) } } }
                    return
                }
                runEvent(e.optString("type"))
            }
            EVT_CARDS -> onCards(payload)
            // A live voice note, played while it is still being spoken (voice/LiveNoteStream.kt).
            EVT_VOICE_NOTE -> (payload as? JSONObject)?.let { com.past9.phoneaos.voice.LiveNoteStream.feed(app, it) }
            EVT_DEVICES -> current?.let { p -> scope.launch { runCatching {
                refreshBrains(p)
                if (shouldRecheck()) probeAndMove(true)
            } } }
            EVT_COMMAND -> (payload as? JSONObject)?.let { c ->
                val lease = inFlight.acquire()
                scope.launch { commands.handle(c) }.invokeOnCompletion { lease.close(); kick.trySend(Unit) }
            }
        }
    }

    // ---- @-mentions (29 Oct 2026): the picker's projects, and a project's own chat ----------------------------------

    private val mentionCache by lazy { MentionCache({ App.graph(app).settings.extra(it) }, { k, v -> App.graph(app).settings.setExtra(k, v) }) }
    private val _mentions by lazy { MutableStateFlow(mentionCache.projects) }
    /** The computer's projects for the '@' picker: the phone's copy at once, refreshed by [refreshMentions]. */
    val mentions: StateFlow<List<MentionProject>> get() = _mentions
    @Volatile private var mentionsAskedAt = 0L

    /**
     * The picker opened: show the kept list now and ask the computer whether it is still current, with the stamp the
     * phone has (a few bytes back when it is). At most once every 20 s, so a picker opened and closed costs nothing.
     */
    fun refreshMentions() {
        val now = System.currentTimeMillis()
        if (now - mentionsAskedAt < 20_000) return
        mentionsAskedAt = now
        scope.launch {
            runCatching { call("chat.mentions", listOf(mentionCache.stamp), 15_000) as? JSONObject }
                .onSuccess { r -> val changed = mentionCache.take(r); _mentions.value = mentionCache.projects; android.util.Log.i("Mentions", "list ${if (changed) "changed" else "same"} (${mentionCache.projects.size} projects, metered=$metered)") }
                .onFailure { mentionsAskedAt = 0L; android.util.Log.w("Mentions", "list not refreshed: ${it.message}") }
        }
    }

    /** A project chat's newest messages, oldest first (data.where by chat: a few rows, never the whole chat table). */
    suspend fun chatRows(chat: String, limit: Int = 40): List<JSONObject> {
        val where = JSONObject().put("chat", chat).put("kinds", JSONArray(listOf("user", "agent", "notice"))).put("limit", limit).put("newestFirst", true)
        val a = call("data.where", listOf("chat_item", where), 30_000) as? JSONArray ?: return emptyList()
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        return RemoteRows.openIn(rows, chat).sortedBy { it.optLong("createdAt") }
    }

    /** Whether a chat on the computer is at work now. */
    suspend fun chatRunning(chat: String): Boolean = runCatching { (call("chat.state", listOf(chat), 15_000) as? JSONObject)?.optBoolean("running") == true }.getOrDefault(chat in running)

    /**
     * A message of his into one of the computer's chats (a project or helper chat), with its pictures. Until 0.15.11 this
     * always sent an empty attachment list, so a photo picked there never reached the computer (29 Oct 2026).
     */
    suspend fun sendTo(chat: String, text: String, images: List<String> = emptyList(), files: List<String> = emptyList()) {
        // His words as they are: photos or files with no words go out with empty text.
        val words = Outgoing.words(text, images, files) ?: return
        deliver(words, images, chat, files = files)
    }

    /**
     * Every picture of a message, saved on the computer first (files.savePasted: one call per picture, its bytes as
     * {$b64}), so chat.send carries only their paths. Same on Wi-Fi and mobile data: pictures are already scaled to
     * 1568 px JPEG on the phone. A picture that fails to go throws, so the message is never sent without it.
     */
    suspend fun uploadImages(images: List<String>): JSONArray = uploadEvery(images, emptyList())

    /**
     * Pictures and files on their way to the computer before the message (files.savePasted, the bytes), so the message
     * carries only their paths THERE. A shared voice note, PDF or document used to be listed by its path on the phone,
     * which the computer cannot open, so it silently never arrived (30 Oct 2026). Every upload is also kept where the
     * chat looks for a picture, so the bubble shows it at once instead of loading it back over the link.
     */
    private suspend fun uploadEvery(images: List<String>, files: List<String>): JSONArray {
        val attachments = JSONArray()
        for (p in images + files) {
            val f = File(p)
            if (!f.isFile) throw java.io.IOException("${f.name} is no longer on this phone.")
            val b64 = android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)
            val saved = call("files.savePasted", listOf(f.name, mimeOf(f.name), JSONObject().put("\$b64", b64)), 120_000) as? JSONObject
                ?: throw java.io.IOException("Your computer didn't keep ${f.name}.")
            attachments.put(saved)
            rememberLocal(saved.optString("path"), f)
        }
        if (images.isNotEmpty() || files.isNotEmpty()) android.util.Log.i("Attach", "uploaded ${attachments.length()} of ${images.size + files.size} (metered=$metered)")
        return attachments
    }

    /**
     * One of the phone's files onto the computer it is linked to (files.savePasted, as his attachments go): what the
     * computer kept, with its path there. For an agent taking a file from the phone (PhoneFileGetTool).
     */
    suspend fun uploadFile(f: File): JSONObject? {
        val b64 = android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)
        val mime = mimeOf(f.name).takeIf { it != "application/octet-stream" }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        return call("files.savePasted", listOf(f.name, mime, JSONObject().put("\$b64", b64)), 120_000) as? JSONObject
    }

    /** The computer answering now, by name, for an agent's tool result (the chat itself never names it, see brainName). */
    fun answeringName(): String = current?.brain?.name?.ifBlank { null } ?: "the linked computer"

    /** What this kind of file is, so the computer reads it the right way. */
    private fun mimeOf(name: String): String = when {
        name.endsWith(".png", true) -> "image/png"; name.endsWith(".webp", true) -> "image/webp"
        name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) -> "image/jpeg"
        name.endsWith(".opus", true) || name.endsWith(".ogg", true) || name.endsWith(".oga", true) -> "audio/ogg"
        name.endsWith(".m4a", true) -> "audio/mp4"; name.endsWith(".mp3", true) -> "audio/mpeg"; name.endsWith(".amr", true) -> "audio/amr"
        name.endsWith(".mp4", true) -> "video/mp4"; name.endsWith(".pdf", true) -> "application/pdf"
        name.endsWith(".txt", true) -> "text/plain"; name.endsWith(".csv", true) -> "text/csv"
        else -> "application/octet-stream"
    }

    /** The copy the chat draws: the very name the downloader would have used, so nothing is fetched back over the link. */
    private fun rememberLocal(pathOnComputer: String, f: File) {
        if (pathOnComputer.isBlank()) return
        UploadedMedia.remember(pathOnComputer, f.absolutePath)
        runCatching {
            val dir = File(app.cacheDir, "linked-media").apply { mkdirs() }
            val ext = pathOnComputer.substringAfterLast('.', "jpg").take(5).lowercase()
            val copy = File(dir, Integer.toHexString(pathOnComputer.hashCode()) + "-" + pathOnComputer.length + "." + ext)
            if (!copy.isFile || copy.length() == 0L) f.copyTo(copy, overwrite = true)
            UploadedMedia.remember(pathOnComputer, copy.absolutePath)
        }
    }

    /** A reply on a project's answer card, with its pictures: into that project chat, its answer back to the main chat. */
    suspend fun replyTo(chat: String, text: String, images: List<String> = emptyList(), files: List<String> = emptyList()) {
        // His words as they are: photos or files with no words go out with empty text.
        val words = Outgoing.words(text, images, files) ?: return
        deliver(words, images, chat, "main", files)
    }

    /** His machines on the link, with their state, for Connections. */
    suspend fun meshDevices(): List<MeshDevice> {
        val raw = call("devices.list", listOf(), 20_000)
        val answering = (state.value as? LinkState.Connected)?.brain?.id
        val ready = health.value.filterValues { it?.ready == true }.keys
        val line = BrainChooser.answeringLine(app, link.brains, answering, ready, busy())
        val availability = statusCache.warning(answering.orEmpty()) { call("devices.status", listOf(), 1_500) as? JSONObject }
        val list = MeshDevice.parse(raw, link.deviceId, answering, ready).map { device ->
            if (device.state == MeshDevice.State.ANSWERING) device.copy(line = if (availability.isNotBlank()) "$line $availability" else line) else device
        }
        // What the link says about each device's last sign of life, so HelperLive knows which computers are gone.
        list.forEach { d -> HelperLive.heardFrom(d.id, d.name, if (d.lastSeen > 0) d.lastSeen else 0L) }
        return list
    }

    /** The web apps the computer's agent taught itself (read only here: they run there). */
    suspend fun learnedApps(): List<com.past9.phoneaos.connections.LearnedApp> = MeshDevice.learned(call("apps.learned", listOf(), 20_000))

    /**
     * The pictures of a row of another chat (a project chat the phone only looks into): each fetched once into the
     * same cache the main chat uses, path on the computer -> path here. On mobile data only when [force] (he tapped).
     */
    suspend fun picturesOf(meta: JSONObject, force: Boolean): Map<String, String> {
        val paths = RemoteRows.mediaPaths(meta)
        if (paths.isEmpty()) return emptyMap()
        val dir = File(app.cacheDir, "linked-media").apply { mkdirs() }
        val out = LinkedHashMap<String, String>()
        val (api, url) = downloader() ?: return emptyMap()
        for (p in paths) {
            val ext = p.substringAfterLast('.', "jpg").take(5).lowercase()
            val f = File(dir, Integer.toHexString(p.hashCode()) + "-" + p.length + "." + ext)
            if (f.exists() && f.length() > 0L) { out[p] = f.absolutePath; continue }
            if (metered && !force) continue
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { api.download(url, p, pass) { input, _ -> f.outputStream().use { input.copyTo(it) } } }; out[p] = f.absolutePath }
        }
        return out
    }

    // ---- give to a helper (Give.kt): his tap only ----------------------------------------------------------------------

    val giveStore: GiveStore get() = GiveStore.of(app)
    private val giveBusy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The helper models he can give a message to, and his default. A computer too old for this has none: nothing shows. */
    suspend fun refreshGive(chat: String = giveChat) {
        giveChat = chat
        keepChoices {
            val list = GiveChoices.of(call("helpers.choices", listOf(chat), 15_000) as? JSONObject)
            // The computer takes a default only from the general list.
            if (chat == SendToChat.MAIN) list else GiveChoices.of(call("helpers.choices", listOf(SendToChat.MAIN), 15_000) as? JSONObject)?.let { list?.beside(it) } ?: list
        }
    }

    /** The chat whose list is kept: a project's own models are in it too. */
    @Volatile private var giveChat = SendToChat.MAIN

    /** The model a tap uses straight away, on every device of his; null asks each time. Throws the computer's own words when it said no, an IOException when none took it. */
    suspend fun setGiveDefault(model: GiveModel?) {
        keepChoices(quiet = false) {
            val general = GiveChoices.of(call("helpers.setDefault", listOf(model?.let { JSONObject().put("account", it.account).put("model", it.model) }), 15_000) as? JSONObject)
            // It answers with the general list: the rows of a project's list he has open stay.
            general?.takeIf { giveChat == SendToChat.MAIN }
        }
        if (giveChat != SendToChat.MAIN) refreshGive()
    }

    private suspend fun keepChoices(quiet: Boolean = true, ask: suspend () -> GiveChoices?) {
        try { ask()?.let { c -> giveStore.update { it.copy(choices = c) } } }
        catch (e: Exception) {
            if (tooOld(e)) giveStore.update { it.copy(choices = null) }
            else if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            if (!quiet) throw if (e is RpcException && rpc?.isOpen == true && !tooOld(e)) e else java.io.IOException(e.message.orEmpty())
        }
    }

    private fun tooOld(e: Exception) = e.message.orEmpty().contains("not available on this device", ignoreCase = true)

    /** His message to a helper on [model]. On disk first; then how it ended, WAITING while no computer has it. Null: nothing to give, or a double tap. */
    suspend fun give(item: ChatItem, model: GiveModel): Giving.State? {
        if (!Give.mayGive(item)) return null
        val source = Give.source(item); val now = System.currentTimeMillis()
        val one = Giving(Giving.GIVE + java.util.UUID.randomUUID(), source, model.name, now, model.account, model.model)
        var mine = false
        giveStore.update { s ->
            mine = Give.mayStart(s.all, source, model, now)
            // One that did not go was refused by the computer: the new one takes its place.
            if (!mine) s else s.copy(all = s.all.filterNot { !it.isReply && it.source == source && it.state != Giving.State.DONE } + one)
        }
        if (!mine) return null
        giveNow(one.id)
        return giveStore.state.value.all.firstOrNull { it.id == one.id }?.state
    }

    /** His words to a helper he started, from its answer: kept here until a computer has them. */
    fun replyToHelper(helper: String, name: String, text: String) {
        if (text.isBlank()) return
        val one = Giving(Giving.REPLY + java.util.UUID.randomUUID(), helper, name, System.currentTimeMillis(), text = text)
        giveStore.update { it.copy(all = it.all + one) }
        scope.launch { giveNow(one.id) }
    }

    fun retryGive(id: String) {
        // His tap now: the day it goes by itself starts again, else an old one would expire before it is tried.
        giveStore.update { s -> s.copy(all = s.all.map { if (it.id != id) it else it.copy(state = Giving.State.WAITING, why = "", at = System.currentTimeMillis()) }) }
        scope.launch { giveNow(id) }
    }

    private suspend fun giveNow(id: String) {
        val one = giveStore.state.value.all.firstOrNull { it.id == id && it.state == Giving.State.WAITING } ?: return
        if (!giveBusy.add(id)) return
        try {
            val until = System.currentTimeMillis() + SendFlow.GIVE_UP_MS
            var fresh = false; var pause = 1_000L
            while (System.currentTimeMillis() < until) {
                awaitLink(SendFlow.LINK_WAIT_MS)
                // No computer: it stays waiting, and goes by itself when one is back (resendGives).
                if (rpc?.isOpen != true) return
                val body = JSONObject().put("sentAt", System.currentTimeMillis()).put("fresh", fresh)
                if (one.isReply) body.put("replyId", id).put("helper", one.source).put("text", one.text)
                else body.put("giveId", id).put("source", one.source).put("account", one.account).put("model", one.model)
                val out = try { call(if (one.isReply) "helpers.reply" else "helpers.give", listOf(body), 15_000) as? JSONObject
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) { null
                } catch (e: RpcException) {
                    // The computer said no: that is an answer. The link going is not.
                    if (rpc?.isOpen == true) {
                        if (tooOld(e)) giveStore.update { it.copy(choices = null) }
                        giveStore.settle(id, Giving.State.FAILED, if (tooOld(e)) "Your computer needs an update first." else e.message.orEmpty())
                        return
                    }
                    null
                }
                when {
                    out?.optBoolean("accepted") == true -> {
                        giveStore.settle(id, Giving.State.DONE)
                        // The list shows the last used first, and that has just changed.
                        if (!one.isReply) scope.launch { refreshGive() }
                        return
                    }
                    out?.optBoolean("stale") == true -> { fresh = true; continue }
                    out?.optBoolean("choose") == true -> { giveStore.settle(id, Giving.State.CHOOSE, out.optString("message")); refreshGive(); return }
                    // The message itself is still on its way there, or being written down.
                    out == null || out.optBoolean("wait") -> { kotlinx.coroutines.delay(pause); pause = (pause * 2).coerceAtMost(15_000) }
                    else -> { giveStore.settle(id, Giving.State.FAILED, out.optString("message")); return }
                }
            }
        } finally { giveBusy -= id }
    }

    /** What is still waiting goes again (the app started, a link came up), with the id it had; a day old, it waits for his tap. */
    private fun resendGives() {
        val now = System.currentTimeMillis()
        for (g in giveStore.state.value.all.filter { it.state == Giving.State.WAITING && it.id !in giveBusy }) {
            if (now - g.at < Outbox.AUTO_RESEND_MS) scope.launch { giveNow(g.id) }
            else giveStore.settle(g.id, Giving.State.FAILED, "It waited more than a day for a computer.")
        }
    }

    /** A helper's card and its steps as the computer has them, for the sheet. Null when it is gone. */
    suspend fun helperView(id: String): com.past9.phoneaos.ui.HelperView? {
        fun item(o: JSONObject, n: Long) = ChatItem(n, o.optString("kind"), o.optString("text"), RemoteRows.withRid(o.optString("meta").ifBlank { "{}" }, o.optString("id")), o.optLong("createdAt"))
        val row = call("data.get", listOf("chat_item", id), 15_000) as? JSONObject ?: return null
        val steps = call("data.where", listOf("chat_item", JSONObject().put("kind", "activity").put("contains", id).put("limit", 60).put("newestFirst", true)), 15_000) as? JSONArray
        return com.past9.phoneaos.ui.HelperView(item(row, 1), (0 until (steps?.length() ?: 0)).mapNotNull { steps?.optJSONObject(it) }
            .filter { JSONObject(it.optString("meta").ifBlank { "{}" }).optString("helper") == id }.sortedBy { it.optLong("createdAt") }.mapIndexed { i, o -> item(o, -(i + 1L)) })
    }

    // ---- send to another chat (SendToChat.kt): his tap only, the ordinary send ------------------------------------------

    val sendToStore: SendToStore get() = SendToStore.of(app)
    private val copyBusy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * His message, word for word with its files, into another chat. It is on disk before anything goes out, so it waits
     * offline and survives a restart like every message of his. A second tap does nothing. Null: there was nothing to
     * send; else true when this tap queued it.
     */
    suspend fun sendCopy(item: ChatItem, picked: SendTarget): Boolean? {
        val words = SendToChat.payload(item) ?: return null
        val key = SendToChat.key(item)
        val id = SendToChat.newId()
        val now = System.currentTimeMillis()
        val to = SendToChat.settled(picked, sendToStore.state.value.copies, now)
        // One that seems to have failed may have landed with its answer lost: it goes again under the id it had.
        sendToStore.state.value.copies.firstOrNull { it.source == key && it.chat == to.chat && it.state == SentCopy.State.FAILED && it.ready }
            ?.let { retryCopy(it.id); return true }
        val waiting = Outbox.entry(item.meta)
        var queued = false
        // Busy before it can be seen: a link coming up now must not take it for one the app stopped on.
        copyBusy += id
        // The tap is claimed first, so a second one cannot start beside the files being copied.
        sendToStore.update { s ->
            queued = SendToChat.maySend(s.copies, key, to.chat, now)
            if (!queued) s else s.copy(
                copies = s.copies.filterNot { it.source == key && it.chat == to.chat } + SentCopy(id, key, to.chat, to.project, to.name, now, text = words.text, voice = waiting?.voice == true),
                recent = SendToChat.remember(to, s.recent))
        }
        if (!queued) { copyBusy -= id; return false }
        try {
            val files = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { keepFiles(id, key, item, words) }
            // Still on this phone with its recording: the copy takes a recording of its own, so either can go first.
            val take = waiting?.takeId?.let { old ->
                val pcm = com.past9.phoneaos.voice.Takes.of(app).audio(old)
                    ?: File(app.filesDir, "dictation/$old.wav").takeIf { it.isFile && it.length() > 44 }?.readBytes()?.let { it.copyOfRange(44, it.size) }
                    ?: throw java.io.IOException("The recording is no longer on this phone.")
                java.util.UUID.randomUUID().toString().also { com.past9.phoneaos.voice.Takes.of(app).enqueue(it, to.chat.takeIf { c -> c != SendToChat.MAIN }, words.text, pcm) }
            }
            sendToStore.update { s -> s.copy(copies = s.copies.map { if (it.id == id) it.copy(files = files, takeId = take, ready = true) else it }) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            sendToStore.settle(id, SentCopy.State.FAILED, e.message.orEmpty().ifBlank { "Could not copy that message." })
            return true
        } finally { copyBusy -= id }
        scope.launch { sendCopyNow(id) }
        return true
    }

    /** The message's files: the computer's own where it has them, and a private copy of whatever this phone still holds. */
    private fun keepFiles(id: String, key: String, item: ChatItem, words: SendToChat.Payload): List<CopyFile> {
        val entry = Outbox.entry(item.meta)
        // What his send kept on this phone, in the order it went (queueMain).
        val sent = File(app.filesDir, "sent-attachments/$key").listFiles()?.sortedBy { it.name.toIntOrNull() ?: Int.MAX_VALUE }?.mapNotNull { it.listFiles()?.firstOrNull() }.orEmpty()
        val mine: List<File?> = when {
            entry != null -> (entry.images + entry.files).map(::File)
            words.files.isEmpty() -> sent
            else -> words.files.mapIndexed { i, f ->
                val path = f.optString("path")
                sent.getOrNull(i)?.takeIf { sent.size == words.files.size } ?: UploadedMedia.local(path)?.let(::File) ?: File(app.cacheDir, "linked-media/" + mediaName(path)).takeIf { it.isFile && it.length() > 0 }
            }
        }
        return mine.mapIndexed { i, f ->
            val there = if (entry == null) words.files.getOrNull(i) else null
            val name = File(there?.optString("name").orEmpty().ifBlank { f?.name ?: "Attachment" }).name
            val here = f?.takeIf { it.isFile }?.let { it.copyTo(File(app.filesDir, "sent-attachments/$id/$i/$name").apply { parentFile?.mkdirs() }, overwrite = true).absolutePath }.orEmpty()
            if (there == null && here.isEmpty()) throw java.io.IOException("$name is no longer on this phone.")
            CopyFile(there, here)
        }
    }

    private fun mediaName(path: String) = Integer.toHexString(path.hashCode()) + "-" + path.length + "." + path.substringAfterLast('.', "jpg").take(5).lowercase()

    private suspend fun sendCopyNow(id: String) {
        val c = sendToStore.state.value.copies.firstOrNull { it.id == id && it.state == SentCopy.State.WAITING && it.ready } ?: return
        if (!copyBusy.add(id)) return
        val main = c.chat == SendToChat.MAIN
        try {
            deliver(c.text, emptyList(), if (main) null else c.chat, null,
                queued = Outbox.Entry(c.id, c.at, c.text, emptyList(), emptyList(), c.takeId, "", c.voice), copy = c)
            sendToStore.settle(id, SentCopy.State.SENT)
            File(app.filesDir, "sent-attachments/$id").deleteRecursively()
            if (main) runCatching { readRunState() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            if (main) { turnRunning = false; publishStatus() }
            android.util.Log.w("RemoteLink", "copy ${id.take(8)} not sent: ${e.message}")
            // No computer answered: it stays waiting and leaves by itself when one is back.
            if (e.message != SendFlow.NO_BRAIN) sendToStore.settle(id, SentCopy.State.FAILED, e.message.orEmpty().ifBlank { "Not sent." })
        } finally { copyBusy -= id }
    }

    /** He tapped a line that says Not sent: the same copy, with the same send id. */
    fun retryCopy(id: String) {
        if (sendToStore.state.value.copies.none { it.id == id && it.ready }) return
        sendToStore.settle(id, SentCopy.State.WAITING)
        scope.launch { sendCopyNow(id) }
    }

    /** Copies waiting for a computer go again (the app started, a link came up); one a day old waits for his tap. */
    private suspend fun resendCopies() {
        val now = System.currentTimeMillis()
        for (id in sendToStore.state.value.copies.filter { it.state == SentCopy.State.WAITING }.map { it.id }) {
            // Looked at again each time: it may have gone, or got its files, while the one before it was sent.
            val c = sendToStore.state.value.copies.firstOrNull { it.id == id && it.state == SentCopy.State.WAITING } ?: continue
            // The app stopped while the files were being copied: it never went, and half of it must not.
            if (!c.ready) { if (c.id !in copyBusy) sendToStore.settle(c.id, SentCopy.State.FAILED, "") }
            else if (now - c.at < Outbox.AUTO_RESEND_MS) runCatching { sendCopyNow(c.id) }
            else if (c.id !in copyBusy) sendToStore.settle(c.id, SentCopy.State.FAILED, "It waited more than a day for a computer.")
        }
    }

    /** The chat is there on the computer that answers now, made when the project had none; else the send ends here. */
    private suspend fun readyChat(c: SentCopy) {
        if (c.chat == SendToChat.MAIN) return
        when (SendToChat.place(c.chat, c.project, refreshSendProjects() ?: throw RpcException("Your computer did not list its chats."))) {
            SendToChat.Place.READY -> {}
            SendToChat.Place.GONE -> throw java.io.IOException(CHAT_GONE)
            SendToChat.Place.CREATE -> call("data.upsert", listOf("project", JSONObject().put("id", c.project).put("chats", JSONArray(listOf(c.chat)))))
        }
    }

    private suspend fun filesOf(c: SentCopy): JSONArray {
        val out = JSONArray()
        for (f in c.files) {
            val there = f.there?.takeIf { hasFile(it.optString("path")) }
            if (there != null) { out.put(there); continue }
            // The computer cleared it, or this is another computer: the phone's own copy goes up.
            if (!File(f.here).isFile) throw java.io.IOException("${f.name} is no longer on the computer.")
            uploadEvery(emptyList(), listOf(f.here)).optJSONObject(0)?.let(out::put)
        }
        return out
    }

    private suspend fun hasFile(path: String): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        // No answer is a weak signal, not a no: it is asked again, and SendFlow leaves this computer when that takes too long.
        while (true) {
            val (api, url) = downloader() ?: throw RpcException("Not connected to a computer right now.")
            try { return@withContext api.has(url, path, pass) } catch (e: java.io.IOException) { kotlinx.coroutines.delay(1_000) }
        }
        @Suppress("UNREACHABLE_CODE") false
    }

    /** His projects from the computer, kept for the picker. Null when it did not answer. */
    suspend fun refreshSendProjects(): List<ProjectInfo>? {
        val list = RunningList.projects(call("data.list", listOf("project")) as? JSONArray ?: return null)
        sendToStore.update { it.copy(projects = list) }
        return list
    }

    /** What a chat runs on, for the picker's second line. */
    suspend fun loadModel(chat: String) {
        val brain = runCatching { call("settings.accounts.chatBrain", listOf(chat), 15_000) as? JSONObject }.getOrNull() ?: return
        val model = brain.optJSONObject("main")?.optJSONObject("using")?.optString("model").orEmpty()
        if (model.isNotBlank()) sendToStore.update { it.copy(models = it.models + (chat to model)) }
    }

    /** A chat's name in the picker: his first message in it. */
    suspend fun chatTitle(chat: String): String? = runCatching {
        val a = call("data.where", listOf("chat_item", JSONObject().put("chat", chat).put("kinds", JSONArray(listOf("user"))).put("limit", 1)), 15_000) as? JSONArray
        a?.optJSONObject(0)?.optString("text")?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(80)
    }.getOrNull()

    // ---- the small way to sync (protocol v2) ------------------------------------------------------------------------

    private fun prefsJson(): JSONObject = JSONObject().put("v", 2).put("metered", metered).put("helpers", helpersOpen || !metered)

    private fun seqKey(pick: Pick) = "remote_seq_${link.deviceId}_${pick.brain.id}"
    private fun loadSeq(pick: Pick): Long = App.graph(app).settings.extra(seqKey(pick))?.toLongOrNull() ?: -1L

    /** Write down how far this phone's copy of that computer's log goes (SeqLedger decides when that is safe). */
    private fun saveSeq(seq: Long) {
        val p = ledgerPick ?: return
        App.graph(app).settings.setExtra(seqKey(p), seq.toString())
    }

    /**
     * One live change, in its turn. A change that throws is not counted as held: the number stops below it and a
     * catch-up in a few seconds asks the computer for it again. One that keeps failing is passed over ([strikes]).
     */
    private suspend fun applyLive(epoch: Int, p: JSONObject) {
        val key = ApplyStrikes.keyOf(p)
        val ok = try {
            applyChange(p); strikes.succeeded(key); true
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            val passOver = strikes.failed(key)
            android.util.Log.w("RemoteLink", "change $key ${if (passOver) "failed again, passed over" else "failed, asked for again"}: ${e.message}")
            passOver
        }
        // A change from a socket that was since replaced belongs to that connection's numbers, not this one's.
        if (epoch != ledgerEpoch) return
        val stamp = SeqStamp.of(p)
        seqLedger.applied(stamp, ok)?.let(::saveSeq)
        if (!ok) retryCatchUpSoon()
        else if (stamp.own == null) quietSoon(epoch)
    }

    /** An older computer's number is safe once the stream has been quiet with the socket up (SeqLedger.quiet). */
    private fun quietSoon(epoch: Int) {
        quietJob?.cancel()
        quietJob = scope.launch {
            delay(QUIET_MS)
            if (epoch == ledgerEpoch && rpc?.isOpen == true) seqLedger.quiet()?.let(::saveSeq)
        }
    }

    /** A change failed: ask the computer again for everything after the last number held. */
    private fun retryCatchUpSoon() {
        if (retryCatchUpJob?.isActive == true) return
        retryCatchUpJob = scope.launch { delay(RETRY_CATCH_UP_MS); runCatching { catchUpNow() } }
    }

    /** Catch up now on the open link, from the number held (a failed change, a reply wake). */
    private suspend fun catchUpNow() {
        if (!protocolV2 || rpc?.isOpen != true) return
        val epoch = ledgerEpoch
        val from = seqLedger.saved
        if (from < 0) return
        seqLedger.beginSync()
        val r = try { catchUp(from) } catch (e: Exception) { seqLedger.endSync(null); throw e }
        if (epoch != ledgerEpoch) return
        when (r) {
            is CatchUp.Done -> seqLedger.endSync(r.cursor)?.let(::saveSeq)
            CatchUp.Partial -> seqLedger.endSync(null)
            CatchUp.Reset -> freshRead(if (metered) FIRST_ROWS else CHAT_ROWS)
        }
    }

    /** A live main-chat row goes after the newest row held here (RemoteRows.liveFloor), never by its sender's clock alone. */
    private fun liveFloor(row: JSONObject): Long? {
        val known = ids.localOrNull(row.optString("id")) != null
        if (known) return null
        val (newestId, newestAt) = runCatching {
            db.query("SELECT MAX(id), MAX(createdAt) FROM chat_items", null).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) to (if (c.isNull(1)) null else c.getLong(1)) else null to null
            }
        }.getOrDefault(null to null)
        return RemoteRows.liveFloor(false, row.optLong("createdAt", System.currentTimeMillis()), newestId, newestAt)
    }

    private fun chatRowCount(): Int = db.query("SELECT COUNT(*) FROM chat_items WHERE kind IN ('user','agent')", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /**
     * The newest of the computer's messages this phone holds (its own notices, file cards and outbox entries are not the
     * computer's): where a fresh read has to reach back to, or there is a hole (ResetFill).
     */
    private fun heldNewestAt(): Long? = db.query(
        "SELECT MAX(createdAt) FROM chat_items WHERE kind IN ('user','agent') AND meta LIKE '%\"rid\"%' AND meta NOT LIKE '%\"outbox\"%' AND meta NOT LIKE '%\"keepLocal\":true%'", null,
    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    /** First thing on every connection: say what this phone wants, then catch up by delta, or read the small first list. */
    private fun warmIds() {
        runCatching {
            db.query("SELECT id, meta FROM chat_items ORDER BY id DESC LIMIT 800", null).use { c ->
                while (c.moveToNext()) {
                    val rid = runCatching { JSONObject(c.getString(1)).optString("rid") }.getOrDefault("")
                    if (rid.isNotBlank()) ids.learn(rid, c.getLong(0))
                }
            }
        }
    }

    private suspend fun connectSync(pick: Pick) {
        loadedKinds.clear()
        warmIds()
        protocolV2 = try { call("device.prefs", listOf(prefsJson()), 15_000); true } catch (e: RpcException) { false }
        if (!protocolV2) {
            seqLedger.endSync(null)
            // An older computer: the way it always was (its own list is bounded).
            runCatching { refreshBrains(pick) }; runCatching { loadCards() }; runCatching { reloadAll() }
            // A helper row that ended while the phone was away takes the computer's word for it (HelperLive).
            runCatching { reconcileHelpers() }
            return
        }
        if (!metered) runCatching { refreshBrains(pick) }
        val epoch = ledgerEpoch
        val from = seqLedger.saved
        val r = if (from >= 0 && chatRowCount() > 0) runCatching { catchUp(from) }.getOrDefault(CatchUp.Reset) else CatchUp.Reset
        val caught = r !is CatchUp.Reset
        if (epoch == ledgerEpoch) when (r) {
            is CatchUp.Done -> seqLedger.endSync(r.cursor)?.let(::saveSeq)
            // Something in the catch-up did not apply: the number stays, so the next catch-up asks for it again.
            CatchUp.Partial -> seqLedger.endSync(null)
            CatchUp.Reset -> runCatching { freshRead(if (metered) FIRST_ROWS else CHAT_ROWS, held = heldAtOpen, syncOpen = true) }
                .onFailure { seqLedger.endSync(null) }
        }
        // The cards ARE the working list and the Home count: read on every link-up, mobile data or not (a few KB), so a
        // helper that ended while the phone was away, or before the computer restarted, can never stay on screen.
        runCatching { loadCards() }
        // A helper row that ended while the phone was away takes the computer's word for it (HelperLive), on every link-up.
        runCatching { reconcileHelpers() }
        if (!metered) runCatching { fullSync(initial = caught) }
    }

    /** What a catch-up came to. */
    private sealed interface CatchUp {
        /** Everything after the number was applied; [cursor] is how far the computer read. */
        data class Done(val cursor: Long) : CatchUp
        /** Applied, but a change failed: the number must not move past it. */
        data object Partial : CatchUp
        /** The computer will not send a delta (unknown number, or too much changed): read afresh. */
        data object Reset : CatchUp
    }

    /**
     * What changed after [seq], applied row by row, in order. A computer from 0.2.169 on answers in pages
     * ({ page: true }: a few hundred changes each, with `more`), so a night away is a few small reads instead of a reset;
     * each page's seq is exact, so it is written down as it lands and a link that drops halfway resumes from there. An
     * older computer ignores the option and answers everything at once, or a reset.
     */
    private suspend fun catchUp(seq: Long): CatchUp {
        var from = seq
        var allApplied = true
        for (round in 0 until MAX_CATCH_UP_PAGES) {
            val v = call("data.since", listOf(from, JSONObject().put("page", true).put("limit", CATCH_UP_PAGE)), 30_000) as? JSONObject ?: return CatchUp.Reset
            if (v.optBoolean("reset")) return CatchUp.Reset
            val a = v.optJSONArray("changes")
            if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let { c ->
                val key = ApplyStrikes.keyOf(c)
                try { applyChange(c); strikes.succeeded(key) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    if (!strikes.failed(key)) allApplied = false
                    android.util.Log.w("RemoteLink", "catch-up change $key failed: ${e.message}")
                }
            }
            from = v.optLong("seq", from)
            if (!v.optBoolean("more")) break
            // A page that all applied is held: a drop on the next page starts from here, not from the beginning.
            if (allApplied) seqLedger.progress(from)?.let(::saveSeq)
            if (round == MAX_CATCH_UP_PAGES - 1) return CatchUp.Reset
        }
        publishStatus()
        return if (allApplied) CatchUp.Done(from) else CatchUp.Partial
    }

    /**
     * Read the main chat afresh, as one step of the numbers: what was written down moves to the seq the read was taken
     * at. [held] is the newest message held before (null: work it out now); [syncOpen]: the caller already began it.
     */
    private suspend fun freshRead(limit: Int, held: Long? = runCatching { heldNewestAt() }.getOrNull(), syncOpen: Boolean = false) {
        val epoch = ledgerEpoch
        if (!syncOpen) seqLedger.beginSync()
        val seq = try { initialLoad(limit, held) } catch (e: Exception) { seqLedger.endSync(null); throw e }
        if (epoch == ledgerEpoch) seqLedger.endSync(seq?.takeIf { it >= 0 })?.let(::saveSeq)
    }

    /**
     * The newest [limit] messages of the main chat and every card waiting for an answer, then, when they do not join up
     * with what the phone already held, the pages in between (or the stale tail goes): see [ResetFill]. Returns the
     * change-log seq the read was taken at (null when the computer gave none).
     */
    private suspend fun initialLoad(limit: Int, held: Long? = runCatching { heldNewestAt() }.getOrNull()): Long? {
        val r = call("data.list", listOf("chat_item", JSONObject().put("v", 2).put("limit", limit).put("withSeq", true)), 60_000) as? JSONObject ?: return null
        val a = r.optJSONArray("rows") ?: return null
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
        rows.forEach(::noteBrainRow)
        db.withTransaction { rows.forEach { putChat(RemoteRows.chat(it, ids, notes)) } }
        // The oldest MESSAGE of the read (the open cards it brings can be weeks old and say nothing about the gap).
        val oldest = rows.filter { RemoteRows.inMainChat(it) && !RemoteRows.isOpenCard(it) }.minOfOrNull { it.optLong("createdAt", Long.MAX_VALUE) }
        val fill = ResetFill(page = ::chatPage, put = { page ->
            page.forEach(::noteBrainRow)
            db.withTransaction { page.forEach { putChat(RemoteRows.chat(it, ids, notes)) } }
            page.forEach { fetchMedia(it) }
        })
        val out = fill.run(held, oldest, r.optBoolean("more"), fetch = !metered)
        if (!out.joined) dropStaleTail(out.oldestAt)
        if (out.pages > 0 || !out.joined) android.util.Log.i("RemoteLink", "fresh read: ${out.pages} page(s) back, ${if (out.joined) "joined up" else "stale tail dropped"} (metered=$metered)")
        // Older rows on the computer: the read said so, or the walk back did (a bounded walk stops at the join and says
        // no more, though the computer has older rows still).
        _earlierMore.value = out.more || r.optBoolean("more")
        publishStatus()
        rows.forEach { fetchMedia(it) }
        rows.forEach { runCatching { cardNoticeIfOpen(it) } }
        return r.optLong("seq", -1L).takeIf { it >= 0 }
    }

    /** One page of the main chat older than [before] and newer than [after] (data.page; a computer before 0.2.169 ignores after). */
    private suspend fun chatPage(before: Long, limit: Int, after: Long): ResetFill.Page? {
        val r = call("data.page", listOf(before, limit, after), 30_000) as? JSONObject ?: return null
        val a = r.optJSONArray("rows")
        val rows = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
        return ResetFill.Page(rows, r.optBoolean("more"), r.optLong("next", -1L).takeIf { it > 0 })
    }

    /**
     * The rows older than [before] could not be joined to the fresh read: they go, so the chat has no hole in it, and
     * Load earlier fetches them again from the computer when he scrolls up. Cards still waiting on him, the phone's own
     * rows (lent questions, file cards) and his messages still in the outbox stay.
     */
    private fun dropStaleTail(before: Long) {
        if (before <= 0L || before == Long.MAX_VALUE) return
        val keep = RemoteAsk.itemIds()
        runCatching {
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM chat_items WHERE createdAt < $before AND kind NOT IN ('question','approval') " +
                    "AND meta NOT LIKE '%\"keepLocal\":true%' AND meta NOT LIKE '%\"outbox\"%'" +
                    if (keep.isEmpty()) "" else " AND id NOT IN (${keep.joinToString(",")})",
            )
        }
    }

    private fun cardNoticeIfOpen(row: JSONObject) { if (row.optString("kind") in setOf("question", "approval") && RemoteRows.isOpenCard(row)) cardNotice(row, false) }

    /** Off mobile data: everything, in the background, so it is all here when it is wanted. */
    private suspend fun fullSync(initial: Boolean) {
        if (initial) freshRead(CHAT_ROWS)
        for (e in LISTS) runCatching { loadEntity(e) }
    }

    /** A list is read when its screen opens (mobile data) and the first time it is asked for on a connection. */
    fun need(vararg entities: String) {
        if (!protocolV2) return
        scope.launch { for (e in entities) runCatching { ensureLoaded(e) } }
    }

    private suspend fun ensureLoaded(entity: String) {
        if (!loadedKinds.add(entity)) return
        try { loadEntity(entity) } catch (e: Exception) { loadedKinds.remove(entity); throw e }
    }

    private suspend fun loadEntity(entity: String) {
        loadedKinds.add(entity)
        val r = call("data.list", listOf(entity, JSONObject().put("v", 2).put("withSeq", true)), 60_000) as? JSONObject ?: return
        val a = r.optJSONArray("rows") ?: return
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
        db.withTransaction {
            when (entity) {
                "goal" -> replace("goals", rows.map { RemoteRows.goal(it, ids) }.onEach { putGoal(it) }.map { it.id })
                "task" -> replace("tasks", rows.map { RemoteRows.task(it, ids) }.onEach { putTask(it) }.map { it.id })
                "memory" -> replace("memories", rows.filter(RemoteRows::isGeneralMemory).map { RemoteRows.memory(it, ids) }.onEach { putMemory(it) }.map { it.id })
                "trigger" -> replace("triggers", rows.map { RemoteRows.trigger(it, ids) }.onEach { db.triggers().upsert(it) }.map { it.id })
            }
        }
    }

    private var resyncJob: Job? = null
    /** The computer says many rows changed: read afresh, small on mobile data, everything off it. */
    private fun resyncSoon() { resyncJob?.cancel(); resyncJob = scope.launch { delay(400); runCatching { loadedKinds.clear(); freshRead(if (metered) FIRST_ROWS else CHAT_ROWS); if (!metered) fullSync(initial = false) } } }

    /** The network changed between mobile data and Wi-Fi: tell the computer; catch up in full on Wi-Fi, stop big transfers on mobile. */
    private fun networkChanged() {
        val net = activeNetwork
        // Signal back while the link is paused (off screen on mobile data) and messages are queued: wake the link just
        // long enough to send them (18 Dec 2026, rural signal). The turn they start keeps it up, then it pauses again.
        if (net != null && _state.value is LinkState.Paused && hasQueued()) {
            android.util.Log.i("RemoteLink", "network back with queued messages: linking to send them")
            _state.value = LinkState.Connecting
            hold(true)
            nextTryAt = 0
            start()
            return
        }
        if (net != null && _state.value !is LinkState.Paused) {
            when (reactToNetwork(true, rpc?.isOpen == true, socketNetwork == null || net == socketNetwork)) {
                NetReaction.ConnectNow -> {
                    if (socketNetwork != null && net != socketNetwork) dropOpening("the network changed")
                    android.util.Log.i("RemoteLink", "network available, link down: connecting now"); retry()
                }
                NetReaction.ReplaceSocket -> {
                    android.util.Log.i("RemoteLink", "network changed under an open link: replacing the socket")
                    detach(); current = null; failures = 0; nextTryAt = 0
                    _state.value = LinkState.Connecting
                    kick.trySend(Unit); start()
                }
                NetReaction.None -> {}
            }
        }
        val now = readMetered()
        if (now == metered) return
        metered = now
        if (now && !foreground) { pauseJob?.cancel(); pauseJob = scope.launch { delay(30_000); if (mayPause()) pause() } }
        android.util.Log.i("RemoteLink", "network is now ${if (now) "metered" else "unmetered"}")
        if (!protocolV2 || rpc?.isOpen != true) return
        syncJob?.cancel(); resyncJob?.cancel()
        scope.launch { runCatching { call("device.prefs", listOf(prefsJson()), 15_000) } }
        if (!now) syncJob = scope.launch { runCatching { fullSync(initial = true) } }
    }

    /** The helpers list is on screen (or left): the computer streams the cards only then while this phone is on mobile data. */
    fun setHelpersOpen(on: Boolean) {
        if (helpersOpen == on) return
        helpersOpen = on
        if (!protocolV2 || rpc?.isOpen != true) return
        scope.launch { runCatching { call("device.prefs", listOf(prefsJson()), 15_000) }; if (on) runCatching { loadCards() } }
    }

    /** Load earlier: the next [PAGE_ROWS] older messages of the main chat. */
    fun loadEarlier() {
        if (!protocolV2 || _earlierLoading.value) return
        _earlierLoading.value = true
        scope.launch {
            try {
                val oldest = db.query("SELECT MIN(createdAt) FROM chat_items WHERE kind IN ('user','agent')", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
                val r = call("data.page", listOf(if (oldest > 0) oldest else null, PAGE_ROWS), 30_000) as? JSONObject ?: return@launch
                val a = r.optJSONArray("rows")
                val rows = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
                db.withTransaction { rows.forEach { putChat(RemoteRows.chat(it, ids, notes)) } }
                rows.forEach { fetchMedia(it) }
                _earlierMore.value = r.optBoolean("more")
            } catch (e: Exception) {
                notice("Couldn't load earlier messages: ${e.message}")
            } finally { _earlierLoading.value = false }
        }
    }

    private fun toolkitsOf(v: Any?): List<com.past9.phoneaos.tools.Toolkit> {
        val a = v as? JSONArray ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("slug").isNotBlank() }
            .map { com.past9.phoneaos.tools.Toolkit(it.optString("slug"), it.optString("name").ifBlank { it.optString("slug") }, it.optString("line"), it.optString("logo"), 0, false, true) }
    }

    /** Every app the computer can connect: read when the Add panel opens, never in the background. */
    suspend fun appCatalog(): List<com.past9.phoneaos.tools.Toolkit> = toolkitsOf(call("apps.catalog", listOf(), 60_000))

    suspend fun searchApps(query: String): List<com.past9.phoneaos.tools.Toolkit> = toolkitsOf(call("apps.search", listOf(query), 30_000))

    /** The computer's agent profiles (id, name): a new account can go straight into one. */
    suspend fun agentProfiles(): List<Pair<String, String>> {
        val a = call("profiles.list", listOf(), 20_000) as? JSONArray ?: return emptyList()
        // General (the default, which holds none of his accounts) is the same as no profile: the phone offers it once, as General.
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id").isNotBlank() && !it.optBoolean("general") }
            .map { it.optString("id") to it.optString("name").ifBlank { "Profile" } }
    }

    /** The computer's profiles with their accounts (General left out: it holds none), for the Profiles section when linked. */
    suspend fun computerProfiles(): List<com.past9.phoneaos.data.AgentProfile> =
        com.past9.phoneaos.data.AgentProfile.fromComputer(call("profiles.list", listOf(), 20_000))

    /** Ask the computer to start connecting [app]; the sign-in link comes back to open in this phone's browser. */
    suspend fun connectApp(app: String, profileId: String): String {
        val v = call("apps.connectLink", listOf(app, profileId), 60_000) as? JSONObject ?: throw RpcException("The computer didn't answer.")
        if (!v.optBoolean("ok")) throw RpcException(v.optString("message").ifBlank { "The computer could not start the sign-in." })
        return v.optString("link")
    }

    /** The apps connected on the computer (Settings > Connections of the linked computer), read when the screen opens. */
    suspend fun connectedApps(): Pair<List<com.past9.phoneaos.tools.Connection>, List<com.past9.phoneaos.tools.Toolkit>> {
        val v = call("apps.status", listOf(), 30_000) as? JSONObject ?: throw RpcException("The computer didn't answer.")
        val a = v.optJSONArray("accounts") ?: JSONArray()
        val accounts = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        // One row per connection id: the computer can list an account once per profile it is in.
        val connected = accounts.distinctBy { it.optString("id") }.map { o -> com.past9.phoneaos.tools.Connection(o.optString("id"), o.optString("app"), o.optString("status").uppercase(), o.optString("label").ifBlank { o.optString("appName") }) }
        val kits = accounts.distinctBy { it.optString("app") }.map { o -> com.past9.phoneaos.tools.Toolkit(o.optString("app"), o.optString("appName").ifBlank { o.optString("app") }, "", o.optString("logo"), 0, false, true) }
        return connected to kits
    }

    // ---- project chats as helper rows, and pictures from the computer ----------------------------------

    private val projectOf = ConcurrentHashMap<String, JSONObject>()
    private val projectRows = ConcurrentHashMap<String, MutableList<JSONObject>>()
    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Project chats the computer already shows with its own helper row in the main chat: the phone adds none for them. */
    private val brainShown: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun noteBrainRow(row: JSONObject) {
        if (row.optString("kind") != "helper") return
        val c = runCatching { JSONObject(row.optString("meta").ifBlank { "{}" }).optString("projectChat") }.getOrDefault("")
        if (c.isNotBlank() && brainShown.add(c)) ids.localOrNull("project-chat:$c")?.let { lid -> scope.launch { runCatching { db.openHelper.writableDatabase.execSQL("DELETE FROM chat_items WHERE id = $lid") } } }
    }

    private fun projectRow(chat: String): ChatItem? {
        if (chat in brainShown || _cards.value != null) return null
        val p = projectOf[chat] ?: return null
        return RemoteRows.projectHelper(p, chat, projectRows[chat].orEmpty().toList(), chat in running, ids)
    }

    // ---- voice notes from the computer ------------------------------------------------------------

    /** The computer's voice notes, copied here once (they are only note names there, in its voice-notes folder). */
    private val noteDir: File by lazy { File(app.filesDir, "linked-notes").apply { mkdirs() } }
    private val noteFailed = ConcurrentHashMap<String, String>()
    private val noteFetching: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val notes = object : RemoteRows.NoteAudio {
        override fun local(name: String): File = File(noteDir, name)
        override fun failed(name: String): String? = noteFailed[name]
        override fun fetching(name: String): Boolean = name in noteFetching
        override val onTap: Boolean get() = metered
    }

    /** Ticks whenever a note starts, lands or fails, so an open voice bubble redraws from [notes] at once. */
    private val _noteTick = kotlinx.coroutines.flow.MutableStateFlow(0)
    val noteTick: kotlinx.coroutines.flow.StateFlow<Int> = _noteTick

    /**
     * A voice note's audio comes over the link with voice.noteAudio (the same call the desktop's own player uses), is
     * saved next to the phone's data and the row then points at it. When it cannot be had, the row says so: it never
     * turns into text on its own.
     */
    private fun fetchNote(row: JSONObject) {
        if (row.optString("kind") != "voice_note") return
        val raw = row.optString("meta").ifBlank { "{}" }
        val meta = runCatching { JSONObject(raw) }.getOrNull() ?: return
        fetchNoteAudio(RemoteRows.noteName(meta), raw, ids.localOrNull(row.optString("id")))
    }

    /** Gets one note by its name and points row [localId] (when known) at the phone's copy. */
    private fun fetchNoteAudio(name: String, rawMeta: String, localId: Long?) {
        if (name.isEmpty() || notes.local(name).let { it.isFile && it.length() > 44 } || !noteFetching.add(name)) return
        _noteTick.value++
        scope.launch {
            try {
                android.util.Log.i("VoiceNote", "fetching $name (metered=$metered)")
                val bytes = try {
                    RemoteRows.noteBytes(call("voice.noteAudio", listOf(name), 120_000)) ?: run { noteFailed[name] = NOTE_GONE; null }
                } catch (e: Exception) {
                    noteFailed[name] = noteError(e); null
                }
                if (bytes != null) {
                    val tmp = File(noteDir, "$name.part")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(notes.local(name))) { tmp.delete(); noteFailed[name] = "Couldn't save the audio on this phone." }
                    else noteFailed.remove(name)
                }
                android.util.Log.i("VoiceNote", "$name: ${bytes?.size ?: 0} bytes, ${noteFailed[name] ?: "saved"}")
                val lid = localId ?: return@launch
                db.chat().get(lid)?.let { item ->
                    val rid = runCatching { JSONObject(item.meta).optString("rid") }.getOrDefault("")
                    val m = RemoteRows.voiceMeta(rawMeta, notes).apply { if (rid.isNotBlank()) put("rid", rid) }
                    db.chat().update(item.copy(meta = m.toString()))
                }
            } finally { noteFetching.remove(name); _noteTick.value++ }
        }
    }

    /** Why a note did not come, in his words: a dropped or slow link is "couldn't reach", anything else keeps the reason. */
    private fun noteError(e: Exception): String {
        val why = e.message ?: e::class.java.simpleName
        val link = e is java.io.IOException || e is kotlinx.coroutines.TimeoutCancellationException ||
            listOf("pong", "timed out", "timeout", "closed", "not connected", "connection", "unreachable").any { why.contains(it, ignoreCase = true) }
        return if (link) "Couldn't reach ${brainName()}. Check your connection and try again." else "Couldn't get the audio from ${brainName()}: $why"
    }

    /**
     * He tapped a computer voice note (play, or Try again): get it now, on Wi-Fi or mobile data alike. Needs only the
     * phone's own row (its note name), never the computer's id, so it works after a restart too.
     */
    fun getNote(localId: Long) = scope.launch {
        val item = db.chat().get(localId) ?: return@launch
        val meta = runCatching { JSONObject(item.meta) }.getOrNull() ?: return@launch
        val name = meta.optString("remoteNote").ifBlank { RemoteRows.noteName(meta) }
        if (name.isEmpty()) return@launch
        noteFailed.remove(name)
        val raw = JSONObject(item.meta).apply { remove("path"); remove("audio"); remove("audioError"); remove("remoteNote") }.toString()
        fetchNoteAudio(name, raw, localId)
    }

    /** He tapped "Try again" on a note whose audio did not come. */
    fun retryNote(localId: Long) = getNote(localId)

    /**
     * His own voice message's recording, from the computer (voice.noteAudio serves `take-<id>.wav`, voice/VoiceMessage.kt):
     * the phone's copy, fetched now if it is not here yet. Null when the computer has no such recording or can't be reached.
     * Never touches the row: his message stays his message.
     */
    suspend fun fetchVoiceMessage(name: String): File? {
        if (!com.past9.phoneaos.voice.VoiceMessage.NOTE_NAME.matches(name)) return null
        val f = notes.local(name)
        if (f.isFile && f.length() > 44) return f
        val bytes = try { RemoteRows.noteBytes(call("voice.noteAudio", listOf(name), 120_000)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            android.util.Log.w("VoiceNote", "voice message $name: ${e.message}"); null
        } ?: return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val tmp = File(noteDir, "$name.part")
            tmp.writeBytes(bytes)
            if (tmp.renameTo(f)) f else { tmp.delete(); null }
        }
    }

    /** Pictures in a chat row are paths on the computer: fetch each once through /v1/file and point the row at the copy. */
    private fun fetchMedia(row: JSONObject) {
        // On mobile data a picture or a voice note comes only when he taps it (fetchMediaFor).
        if (metered) return
        fetchNow(row)
    }

    /** He tapped a picture or a note that was left on the computer to save data. */
    fun fetchMediaFor(localId: Long) {
        scope.launch {
            val item = db.chat().get(localId) ?: return@launch
            if (item.kind == "voice") { getNote(localId); return@launch }
            val rid = ids.remote(localId) ?: runCatching { JSONObject(item.meta).optString("rid") }.getOrDefault("").ifBlank { return@launch }
            fetchNow(JSONObject().put("id", rid).put("kind", if (item.kind == "voice") "voice_note" else item.kind).put("meta", item.meta))
        }
    }

    private fun fetchNow(row: JSONObject) {
        fetchNote(row)
        val meta = runCatching { JSONObject(row.optString("meta").ifBlank { "{}" }) }.getOrNull() ?: return
        val paths = RemoteRows.mediaPaths(meta).filter { !File(it).exists() }
        if (paths.isEmpty()) return
        scope.launch {
            val (api, url) = downloader() ?: return@launch
            val dir = File(app.cacheDir, "linked-media").apply { mkdirs() }
            val local = HashMap<String, String>()
            for (p in paths) runCatching {
                UploadedMedia.local(p)?.let { known -> local[p] = known; return@runCatching }
                val ext = p.substringAfterLast('.', "jpg").take(5).lowercase()
                val f = File(dir, Integer.toHexString(p.hashCode()) + "-" + p.length + "." + ext)
                if (!f.exists() || f.length() == 0L) api.download(url, p, pass) { input, _ -> f.outputStream().use { input.copyTo(it) } }
                local[p] = f.absolutePath
            }
            if (local.isEmpty()) return@launch
            val lid = ids.localOrNull(row.optString("id")) ?: return@launch
            db.chat().get(lid)?.let { db.chat().update(it.copy(meta = RemoteRows.withLocalMedia(JSONObject(it.meta), local).toString())) }
        }
    }

    /** Where a device command's file comes from: the brain answering now, with this phone's pass. */
    fun downloader(): Pair<RemoteApi, String>? = current?.let { RemoteApi(clientFor(it.brain.fp)) to it.url }
    val pass: String get() = link.pass

    // ---- a file an agent showed on the computer (media.fetch, desktop 0.2.118 and later) -------------

    /** The files an agent showed, as this phone holds them: one cache for the whole app run. */
    val shownFiles: MediaFiles by lazy { MediaFiles(File(app.cacheDir, "shown-media")) }
    private var shownServe: MediaServe? = null

    /** Why the last ask for a shown file did not come, in words a row can show. */
    @Volatile
    var mediaProblem: String = ""
        private set

    /** What a chat row says a shown file is: its token, and enough to draw it before a byte is asked for. */
    fun shownFromMeta(meta: JSONObject): ShownFile? {
        val token = meta.optString("token").trim()
        val size = meta.optLong("size", 0L)
        if (token.isEmpty() || size <= 0L) return null
        return ShownFile(
            chat = meta.optString("chat").ifBlank { "main" },
            token = token,
            name = meta.optString("name").ifBlank { "file" },
            mime = meta.optString("mime").ifBlank { "application/octet-stream" },
            kind = meta.optString("kind").ifBlank { "video" },
            size = size,
        )
    }

    /** One chunk of a shown file, from the computer. Null when it could not come, and [mediaProblem] says why. */
    private suspend fun shownChunk(info: ShownFile, offset: Long, length: Int): ByteArray? = try {
        val ask = JSONObject().put("chat", info.chat).put("token", info.token).put("offset", offset).put("length", length)
        val answer = call("media.fetch", listOf(ask), 90_000) as? JSONObject
        val b64 = answer?.optJSONObject("bytes")?.optString("\$b64").orEmpty()
        if (b64.isEmpty()) {
            mediaProblem = oldComputer(answer?.optString("error").orEmpty())
                .ifBlank { "The computer did not send that file." }
            null
        } else {
            java.util.Base64.getDecoder().decode(b64)
        }
    } catch (e: Exception) {
        mediaProblem = oldComputer(e.message.orEmpty()).ifBlank { "The computer did not answer." }
        null
    }

    /** The whole file on this phone: a picture has to be here before it can be drawn. */
    suspend fun shownWhole(info: ShownFile): File? {
        mediaProblem = ""
        val held = shownFiles.note(info)
        return if (shownFiles.whole(held) { offset, length -> shownChunk(info, offset, length) }) held.path else null
    }

    /** The address this phone's own player reads a video at, the server started on first use. */
    suspend fun shownUrl(info: ShownFile): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        mediaProblem = ""
        val serve = shownServe ?: MediaServe(shownFiles) { file, offset, length -> shownChunk(file, offset, length) }.start().also { shownServe = it }
        shownFiles.note(info)
        serve.url(info.token)
    }

    /**
     * "not available on this device" is what the device link answers when the computer has no such RPC at all, which
     * means its Agent is older than this app: 0.2.118 drew the card but shipped no media.fetch. Say what to do about it
     * instead of showing a phrase that reads like the file is missing.
     */
    private fun oldComputer(error: String): String =
        if (error.contains("not available on this device", ignoreCase = true)) {
            "This file is on your computer, and the Agent there is too old to send it. Update Agent on the computer (0.2.119 or newer) and it plays here."
        } else {
            error.trim()
        }

    companion object {
        /** The longest wait between tries. */
        const val MAX_BACKOFF_MS = 30_000L
        /** How long a socket may take to open before a check may replace it. */
        const val CONNECT_GRACE_MS = 20_000L
        /** A link that stayed up this long was fine; the next failure starts the waits from 1 s again. */
        const val STABLE_MS = 10_000L
        const val CHAT_ROWS = 400
        /** The first read on mobile data: the newest messages. */
        const val FIRST_ROWS = 20
        /** Load earlier: how many at a time. */
        const val PAGE_ROWS = 20
        /** The small lists, read on Wi-Fi or when their screen opens. */
        val LISTS = listOf("goal", "task", "memory", "trigger")
        const val NOTE_GONE = "The computer no longer has this voice note."
        const val EVT_DATA = "agent:evt:data.changed"
        const val EVT_CHAT = "agent:evt:chat.event"
        const val EVT_DEVICES = "agent:evt:devices.changed"
        const val EVT_CARDS = "agent:evt:helpers.cards"
        const val EVT_VOICE_NOTE = "agent:evt:voice.note"
        /** How long the cards stay with no link to the computer that sent them. */
        const val STALE_CARDS_MS = 20_000L
        /** How many rows one connect asks the computer about (a handful in practice; the cap keeps the read small). */
        const val MAX_HELPER_CHECKS = 40
        const val EVT_COMMAND = "device.command"
        /** An older computer's change number counts once its stream has been quiet this long (SeqLedger.quiet). */
        const val QUIET_MS = 2_000L
        /** A change that failed is asked for again this long after (a catch-up from the number held). */
        const val RETRY_CATCH_UP_MS = 5_000L
        /** The chat he picked is not on the computer any more. */
        const val CHAT_GONE = "That chat was deleted."
        /** A reply that came between turns rings once the rows have settled for this long (one ring for a burst). */
        const val REPLY_SETTLE_MS = 2_500L
        /** A paged catch-up: changes per page, and pages before a fresh read is cheaper. */
        const val CATCH_UP_PAGE = 300
        const val MAX_CATCH_UP_PAGES = 60
        /** A reply wake whose row has not come over the link by then rings from the wake's own words. */
        const val REPLY_WAKE_FALLBACK_MS = 25_000L
        /** The replies that already rang, kept across restarts (ReplyRows.kt). */
        const val RUNG_KEY = "remote_rung_replies"
    }
}

/**
 * The phone's link, if any. Stored in the same Keystore-encrypted prefs as the app's keys ([com.past9.phoneaos.data.SettingsStore.extra]);
 * the computer's rows live in their own database file (linked.db), apart from the phone's own data, which is never touched.
 */
object RemoteHub {
    private const val KEY = "remote_link"
    private val _session = MutableStateFlow<RemoteSession?>(null)
    /** Non-null while the phone uses a computer's agent. */
    val session: StateFlow<RemoteSession?> = _session
    /** A link code that arrived from outside (agent://pair from the camera app): the link screen opens with it. */
    val pendingOffer = MutableStateFlow<String?>(null)
    private val _link = MutableStateFlow<Link?>(null)
    /** The saved link, on or off. */
    val link: StateFlow<Link?> = _link
    @Volatile private var db: AppDb? = null
    @Volatile private var loaded = false

    private fun linkedDb(app: Context): AppDb = db ?: synchronized(this) {
        db ?: androidx.room.Room.databaseBuilder(app, AppDb::class.java, "linked.db").fallbackToDestructiveMigration(true).build().also { db = it }
    }

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        val l = Link.from(App.graph(context).settings.extra(KEY))
        _link.value = l
        if (l != null && l.on) open(context.applicationContext, l)
    }

    fun save(context: Context, link: Link) {
        App.graph(context).settings.setExtra(KEY, link.toJson())
        _link.value = link
    }

    private fun open(app: Context, l: Link) {
        _session.value?.close()
        val s = RemoteSession(app, l, linkedDb(app))
        App.graph(app).runtime.remote = s
        _session.value = s
        s.start()
        // Messages a stopped app left in the outbox go now (Outbox.kt): with the same send ids, so none arrives twice.
        s.resendOutbox()
        // Wake-ups reach the phone through their own tiny link while the app is off screen.
        runCatching { com.past9.phoneaos.wakeup.WakeChannel.ensure(app) }
    }

    /** Just paired: keep the pass and brains, start using them. */
    fun linked(context: Context, p: Paired) {
        val app = context.applicationContext
        val l = Link(p.meshId, p.deviceId, p.pass, p.nodeName, p.brains, System.currentTimeMillis(), on = true)
        save(app, l)
        loaded = true
        open(app, l)
    }

    /** Linked but using this phone's own agent (off), or back to the computer (on). Nothing is forgotten either way. */
    fun setOn(context: Context, on: Boolean) {
        val app = context.applicationContext
        val l = _link.value ?: return
        save(app, l.copy(on = on))
        if (on) open(app, l.copy(on = true)) else stopSession(app)
    }

    /** Forget the link: the pass and the copy of the computer's data go; this phone's own data stays as it was. */
    fun unlink(context: Context) {
        val app = context.applicationContext
        stopSession(app)
        App.graph(app).settings.setExtra(KEY, null)
        _link.value = null
        App.graph(app).whatsAppBridge.clear()
        synchronized(this) { db?.close(); db = null }
        app.deleteDatabase("linked.db")
    }

    private fun stopSession(app: Context) {
        _session.value?.close()
        _session.value = null
        App.graph(app).runtime.remote = null
        runCatching { com.past9.phoneaos.wakeup.WakeChannel.stop(app) }
    }

    fun onForeground() { _session.value?.onForeground() }

    /**
     * The computer's reply wake came on the always-on wake channel: a reply is waiting. The app's own link may be let
     * go (mobile data, off screen), so nothing else would bring it; this does, catches up, and rings from the rows.
     */
    fun replyWake(context: Context, wake: JSONObject? = null) {
        init(context)
        _session.value?.replyWake(wake)
    }
    fun onBackground() { _session.value?.onBackground() }
}
