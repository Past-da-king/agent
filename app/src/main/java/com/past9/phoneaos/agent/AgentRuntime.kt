package com.past9.phoneaos.agent

import android.content.Context
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TurnRow
import com.past9.phoneaos.remote.NewChatOutcome
import com.past9.phoneaos.tools.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** The Claude-subscription engine: runs a whole turn itself (Agent SDK), our tools over MCP. */
interface SubscriptionEngine {
    val ready: Boolean
    /** The stored sign-in was rejected: forget it so Settings asks the user to sign in again. */
    fun forgetBadSignIn() {}
    /**
     * @param role "main" = the orchestrator (only the phone's MCP tools, no web or shell of its own);
     *   "helper" = a worker that does the actual job.
     * @param model null = the user's chosen subscription model.
     */
    fun turn(prompt: String, system: String, resume: String?, mcpUrl: String, mcpToken: String, images: List<String> = emptyList(),
             model: String? = null, role: String = "main"): kotlinx.coroutines.flow.Flow<JSONObject>
    /** The harness can fork a running session (new session, same transcript so far). Codex and OpenCode can't: their branches start fresh with a handoff. */
    val canFork: Boolean get() = false
    /** Like [turn] but forked off `parent`: the new session starts with everything `parent` has done so far. */
    fun forkTurn(prompt: String, system: String, parent: String, mcpUrl: String, mcpToken: String, images: List<String> = emptyList(),
                 model: String? = null, role: String = "main"): kotlinx.coroutines.flow.Flow<JSONObject> = turn(prompt, system, null, mcpUrl, mcpToken, images, model, role)
}

/** Who a system prompt is for. */
enum class PromptRole { MAIN, HELPER, ROUTINE }

/** A helper the main agent set going: it lives until its job is done, the user stops it, or the app closes. */
data class HelperRun(val id: Long, val label: String, val task: String, val startedAt: Long, val job: Job)

/** What the top bar shows. */
data class AgentStatus(val working: Boolean = false, val label: String = "", val helpers: Int = 0)

/** Hooks into the phone that the runtime needs but should not own (so tests can fake them). */
interface PhoneBridge {
    fun notify(title: String, body: String, questionItemId: Long? = null, options: List<String> = emptyList())
    /**
     * A note whose chat row is [item]: the same notification, and tapping it opens the chat at that row, so the
     * message the shade showed is the message in front of him (7 Dec 2026).
     */
    fun notifyAt(title: String, body: String, item: Long) = notify(title, body)
    fun openLink(url: String)
    fun workStarted()
    fun workFinished()
    /**
     * A turn in the chat has just ended and the last thing the agent said was [reply]. The phone tells the user with a
     * notification, unless the chat is already on screen in front of them (issue #15).
     */
    /** [internal]: the turn was set off by a report (helper, routine, card), not by the person: see ReplyNotice. */
    fun replyPosted(reply: String, internal: Boolean = false) {}
    /** How many helpers are working now: the "Agent is working" notification shows it, and a safety-net check runs while there are any. */
    fun helpersChanged(count: Int) {}
}

/**
 * The ONE agent. Owns the conversation, builds the system prompt (memory, tasks, time), runs the
 * provider-neutral loop on the app's own scope so it keeps going when the screen goes away, and
 * turns everything the loop does into chat items the UI renders.
 */
class AgentRuntime(
    private val context: Context,
    val db: AppDb,
    val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val phone: PhoneBridge,
    /** Overridable for tests: build a provider from settings. */
    private val providerFactory: (SettingsStore) -> LlmProvider? = ::defaultProvider,
    /** Routines call this when they change, to (re)schedule WorkManager jobs. */
    var onRoutineChanged: suspend (com.past9.phoneaos.data.TriggerRow?) -> Unit = {},
    var onRoutineDeleted: suspend (Long) -> Unit = {},
    var subscription: SubscriptionEngine? = null,
    /** Overridable for tests: build the provider a route runs on (provider, key, address, allow plain http, session id). */
    private val routeProviderFactory: (Provider, String, String, Boolean, () -> String) -> LlmProvider = { p, k, b, h, s -> providerFor(p, k, b, h, s) },
) {
    /** People (the personal CRM, issue #13). One repository: the screens and the tools read and write the same rows. */
    val people = com.past9.phoneaos.people.PeopleRepository(db.people())

    /**
     * The route's account and model, or null to run on the default power source exactly as before. A route that cannot be
     * used throws a [RouteFailure] that names it; it never falls back to the default.
     */
    private fun routed(route: com.past9.phoneaos.data.ModelRoute): ModelRouting.Pick.Routed? = when (val p = ModelRouting.resolve(route, settings.state.value) { settings.apiKey(it) }) {
        ModelRouting.Pick.Default -> null
        is ModelRouting.Pick.Routed -> p
        is ModelRouting.Pick.Broken -> throw RouteFailure(p.message)
    }

    private fun routedProvider(r: ModelRouting.Pick.Routed): LlmProvider = routeProviderFactory(r.provider, r.key, r.baseUrl, r.allowHttp) { conversationId(settings) }

    /** Runs a routed turn; when the provider refuses it, the error names the route. A turn on the default is untouched. */
    private suspend fun <T> onRoute(r: ModelRouting.Pick.Routed?, block: suspend () -> T): T = try { block() } catch (e: CancellationException) { throw e } catch (e: ProviderException) {
        if (r == null) throw e else throw ModelRouting.failed(r, friendlyError(e))
    }

    /** Our tools, served to Claude Code on 127.0.0.1 with a per-install token. Started on first use. */
    val mcp by lazy {
        com.past9.phoneaos.runtime.LocalMcpServer(settings.localToken(), { tools() }, { ChatContext("main", interactive = true) },
            // A routine on the subscription shares this endpoint, with its own tools.
            helper = { id -> checkRoutes[id] ?: helperCtx[id]?.let { ctx -> (if (ctx.agentLabel == "routine") routineTools() else tools(forHelper = true)) to ctx } },
            // A branch has its own endpoint, so its step budget and its activity are its own.
            branch = { id -> branches[id]?.let { b -> tools(turn = b.turn) to branchCtx.getValue(id) } },
            // Card scripts: read-only app tools, and nobody to approve, so anything that writes is refused.
            card = { workerTools().filter { it.spec.name.startsWith("apps_") || it.spec.name.startsWith("COMPOSIO_") } to QuietContext() }).start()
    }
    private val _status = MutableStateFlow(AgentStatus())
    val status: StateFlow<AgentStatus> = _status
    /** Set while the phone is linked to a computer: the computer runs the turns (remote/RemoteSession.kt). */
    @Volatile var remote: com.past9.phoneaos.remote.RemoteSink? = null
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<String>>()
    /** Questions the MAIN agent is waiting on: typing in the chat answers these (helpers' questions are answered by tapping). */
    private val mainQuestions = ConcurrentHashMap.newKeySet<Long>()
    private val turnLock = Mutex()
    /** Main-agent turns: the user's messages and helper results coming back. */
    private val turnJobs = ConcurrentHashMap.newKeySet<Job>()

    /** Helpers working right now, by their chat item id. */
    private val helpers = ConcurrentHashMap<Long, HelperRun>()
    private val helperCtx = ConcurrentHashMap<Long, ToolContext>()
    /** The start-up self-check's own tiny tool list, served on /mcp/h/<id> while it runs. */
    private val checkRoutes = ConcurrentHashMap<Long, Pair<List<Tool>, ToolContext>>()
    private val checkIds = java.util.concurrent.atomic.AtomicLong(8_000_000_000L)
    /** A finished helper's own conversation (or its harness session), so it can be sent back to try again. */
    private val helperHistory = ConcurrentHashMap<Long, MutableList<Msg>>()
    private val helperSession = ConcurrentHashMap<Long, String>()
    /** Messages for helpers that are still working: each reads its queue before every step. */
    private val steerInbox = ConcurrentHashMap<Long, java.util.concurrent.ConcurrentLinkedQueue<String>>()

    /** The main agent may do a small job itself: at most this many action steps per turn, then it must delegate. */
    class StepBudget(val max: Int = 5) { @Volatile var used = 0 }
    /** The main line, and the branches forked off it while it works (double texting). */
    private val lineSeq = java.util.concurrent.atomic.AtomicLong()
    private val mainLine = Line("main", lineSeq.incrementAndGet())
    private val mainTurn = Turn(mainLine)
    private val mainBudget get() = mainLine.budget
    /** Lines whose turn is running (or queued) right now. A message sent while any is non-empty forks instead of waiting. */
    private val activeLines = ConcurrentHashMap<String, Line>()
    private val mainPending = java.util.concurrent.atomic.AtomicInteger()
    private val branches = ConcurrentHashMap<Long, Branch>()
    private val branchCtx = ConcurrentHashMap<Long, ToolContext>()
    /** Branches that have finished but are not yet folded back into the main line. */
    private val unmerged = java.util.concurrent.atomic.AtomicInteger()
    /** Helper id -> the branch that started it: its result goes back to that branch, not the main line. */
    private val helperBranch = ConcurrentHashMap<Long, Long>()
    /** Messages are admitted one at a time, in the order they were sent, so rapid ones chain correctly. */
    private val admitTail = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    /** Decides how a message sent mid-work relates to the work running. */
    var branchPolicy: BranchPolicy = HeuristicPolicy

    /** An action tool in the main agent's hands: it counts against the per-turn step budget. */
    private class Budgeted(private val inner: Tool, private val budget: StepBudget) : Tool {
        override val spec = inner.spec
        override suspend fun run(input: JSONObject, ctx: ToolContext): String {
            if (budget.used >= budget.max) return "Step limit: you've used your ${budget.max} steps for this turn. This job is bigger than a quick one, so hand it to a helper with delegate and put what you've found so far in the brief."
            budget.used++
            return inner.run(input, ctx)
        }
    }
    /** The main agent's hard ceiling for one turn: every tool call counts, memory searches included. */
    private class Capped(private val inner: Tool, private val calls: StepBudget) : Tool {
        override val spec = inner.spec
        override suspend fun run(input: JSONObject, ctx: ToolContext): String {
            val escape = inner.spec.name in setOf("delegate", "ask_user", "report", "notify_user")
            if (calls.used >= calls.max && !escape) return "Step limit: ${calls.max} tool calls for this turn. Stop and answer, or hand the rest to a helper with delegate."
            if (calls.used < calls.max) calls.used++
            return inner.run(input, ctx)
        }
    }
    /**
     * A worker tool in a helper's hands: when the main agent answered or sent back a request the tool made
     * of the user, the helper hears it from the tool (pushed back: in place of the tool's own "declined").
     */
    private inner class Gated(private val inner: Tool) : Tool {
        override val spec = inner.spec
        override suspend fun run(input: JSONObject, ctx: ToolContext): String {
            val helper = ctx.agentLabel.removePrefix("helper-").toLongOrNull()
            // A helper's notification goes to the main agent, which decides whether the user hears it.
            if (helper != null && spec.name == "notify_user") {
                deliver("[Helper #$helper \"${helpers[helper]?.label ?: "helper"}\" wanted to notify the user] ${input.optString("title")}: ${input.optString("body")}\n" +
                    "(They don't see this unless you pass it on with notify_user or tell them. If it's only progress, HOLD.)")
                return "Passed to ${agentName()}, who tells the user if it matters. Put anything they need in your result."
            }
            val out = inner.run(input, ctx)
            val id = helper ?: return out
            val notes = redirects.remove(id)?.toList().orEmpty()
            if (notes.isEmpty()) return out
            val back = notes.filter { it.startsWith(PUSHED) }.map { it.removePrefix(PUSHED) }
            return if (back.isNotEmpty()) EscalationGate.pushedBack(agentName(), back) else out + "\n\n" + notes.joinToString("\n")
        }
    }

    private val _running = MutableStateFlow<List<HelperRun>>(emptyList())
    val running: StateFlow<List<HelperRun>> = _running
    /** Helper results waiting for the main agent to read them (with the helper whose request it is, for a request). */
    private data class Inbound(val note: String, val origin: Long?, val escalation: Long? = null)
    private val inbox = java.util.concurrent.ConcurrentLinkedQueue<Inbound>()
    private val resumeLock = Mutex()
    /** Helpers the database says are still working (for the safety-net check). */
    suspend fun workingHelperRows(): Int = db.chat().workingHelpers()

    /** A helper's request for the user, waiting on the main agent's triage (one per helper: it's blocked until then). */
    private class Escalation(val helperId: Long, val label: String, val kind: EscalationGate.Kind, val question: String, val options: List<String>,
                             val result: CompletableDeferred<EscalationGate.Triage> = CompletableDeferred(), @Volatile var reminded: Boolean = false)
    private val escalations = ConcurrentHashMap<Long, Escalation>()
    /** What the main agent said instead of the user, for the helper's tool result (helper id -> lines). */
    private val redirects = ConcurrentHashMap<Long, java.util.concurrent.ConcurrentLinkedQueue<String>>()
    val escalationLog = EscalationLog(java.io.File(context.filesDir, "escalations.jsonl"))

    /** Helpers the main agent kept, with their context, to hand later jobs to. */
    val pins = com.past9.phoneaos.data.PinnedAgentStore(java.io.File(context.filesDir, "pinned"))

    private fun agentName() = settings.state.value.agentName.takeIf { it.isNotBlank() && it != "Your agent" } ?: "The main agent"

    private fun refreshHelpers() {
        _running.value = helpers.values.sortedBy { it.startedAt }
        _status.value = _status.value.copy(helpers = helpers.size)
        runCatching { phone.helpersChanged(helpers.size) }
    }

    /** Servers and computers the user connected; the agent hands them heavy work over SSH. */
    val machines = com.past9.phoneaos.machines.MachineService(com.past9.phoneaos.machines.MachineStore(settings))
    val composio = ComposioClient({ settings.composioKey() }, settings.installId())
    /** Web apps the agent taught itself (WhatsApp Web, Reddit...): the tools it wrote for each, run in the signed-in browser. */
    val learned = com.past9.phoneaos.connections.LearnedStore(settings)
    val pageRunner = com.past9.phoneaos.connections.EnginePageRunner(context)
    /** Profiles (parts of the user's life, each a set of connected accounts) and each account's rules. */
    val profiles = com.past9.phoneaos.data.ProfileStore(context)
    /** The profile each helper was handed (helper id -> profile id): it may only use that profile's accounts. */
    private val helperProfile = ConcurrentHashMap<Long, String>()
    /** Helpers started together for one answer: held until all of them finish, then reported as one message. */
    private val helperBatch = ConcurrentHashMap<Long, String>()
    private val batchResults = ConcurrentHashMap<String, java.util.concurrent.ConcurrentLinkedQueue<Pair<Long, String>>>()

    fun profileOf(ctx: ToolContext): com.past9.phoneaos.data.AgentProfile? =
        ctx.agentLabel.removePrefix("helper-").toLongOrNull()?.let { helperProfile[it] }?.let { profiles.find(it) }

    private val accountCache = ConcurrentHashMap<String, Pair<Long, List<com.past9.phoneaos.data.AccountRef>>>()
    /** The user's signed-in accounts for these app slugs (cached a minute; unknown slugs are simply empty). */
    suspend fun appAccounts(slugs: List<String>): List<com.past9.phoneaos.data.AccountRef> = slugs.flatMap { slug ->
        accountCache[slug]?.takeIf { System.currentTimeMillis() - it.first < 60_000 }?.second ?: run {
            val k = settings.composioKey()?.trim()
            val list = if (k != null && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(k))
                com.past9.phoneaos.tools.ComposioConnect.accounts(k, listOf(slug))[slug].orEmpty().filter { it.status == "ACTIVE" }
                    .map { com.past9.phoneaos.data.AccountRef(it.id, slug, it.label.ifBlank { com.past9.phoneaos.tools.AppCatalog.name(slug) }) }
            else composio.connections().filter { it.toolkit == slug && it.status == "ACTIVE" }.map { com.past9.phoneaos.data.AccountRef(it.id, slug, it.label) }
            list.also { accountCache[slug] = System.currentTimeMillis() to it; profiles.followReconnected(slug, it) }
        }
    }
    val appGuard = com.past9.phoneaos.tools.AppGuard({ profiles.rules(it) }, { slugs -> slugs.flatMap { s -> runCatching { appAccounts(listOf(s)) }.getOrDefault(emptyList()) } }, ::profileOf)

    /** A new account got connected mid-task: a helper's own profile takes it, and the user is offered to file it. */
    private suspend fun accountConnected(ctx: ToolContext, acc: com.past9.phoneaos.data.AccountRef) {
        accountCache.remove(acc.slug)
        profileOf(ctx)?.let { profiles.setMember(it.id, acc, true) }
        com.past9.phoneaos.system.UiBus.addToProfile.emit(acc)
    }
    /** The user's live cards (the same store the UI shows). */
    val cards: com.past9.phoneaos.cards.CardStore get() = com.past9.phoneaos.App.graph(context).cards

    init {
        // Same for branches: one still marked running was cut off. Keep what it did and fold it back into the main line cleanly.
        // Its own turn (not inside the launch above), so awaitIdle and the merge bookkeeping see it.
        launchTurn {
            val rows = db.chat().all().first().filter { it.kind == "branch" }
            rows.filter { JSONObject(it.meta).optString("state") == "running" }.forEach { r ->
                db.chat().update(r.copy(meta = JSONObject(r.meta).put("state", "interrupted").put("error", "Interrupted when the app closed.").toString()))
                db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_interrupted_by_close, r.text.take(80))))
            }
            unmerged.set(rows.count { !JSONObject(it.meta).optBoolean("merged") })
            if (unmerged.get() > 0) mergeBranches()
        }
    }

    /**
     * The app died (a crash, or Android reclaimed it) while helpers were working. Each one is started again where it
     * left off, so a dead app no longer loses the job. A helper that keeps taking the app down with it gets
     * [MAX_RESUMES] tries, then is marked failed, so a bad job can't crash-loop the app.
     */
    internal suspend fun resumeCutOffHelpers(atStart: Boolean = false) = resumeLock.withLock {
        val now = System.currentTimeMillis()
        // Working or paused, and not running in this process. On the safety-net check a helper started a moment ago is left alone.
        val cut = db.chat().all().first().filter { r ->
            r.kind == "helper" && JSONObject(r.meta).optString("state").let { it == "working" || it == "interrupted" } && !helpers.containsKey(r.id) &&
                (atStart || now - JSONObject(r.meta).optLong("startedAt", 0) > 45_000)
        }
        // The subscription runtime can take a moment to be ready on a fresh start.
        if (cut.isNotEmpty() && settings.state.value.mode == PowerMode.SUBSCRIPTION) repeat(20) { if (subscription?.ready != true) kotlinx.coroutines.delay(500) }
        val picked = mutableListOf<String>()
        for (row in cut) {
            val meta = JSONObject(row.meta)
            val steps = meta.optInt("steps")
            // A helper that got further since its last pick-up isn't crash-looping: the count starts again.
            val tries = if (meta.has("stepsAtResume") && steps > meta.optInt("stepsAtResume")) 0 else meta.optInt("resumes")
            val st = settings.state.value
            val sub = subscription?.takeIf { st.mode == PowerMode.SUBSCRIPTION && it.ready }
            val provider = if (sub == null) runCatching { providerFactory(settings) }.getOrNull() else null
            if (tries >= MAX_RESUMES) {
                meta.put("state", "failed").put("result", "Interrupted when the app closed, and it didn't get further after $tries tries.")
                meta.remove("now")
                db.chat().update(row.copy(meta = meta.toString()))
                HelperCheckpoint.clear(db, row.id)
                continue
            }
            if (sub == null && provider == null) {
                // No AI to run it on right now (nothing set up, or the subscription isn't ready). Keep it; the next start or check tries again.
                if (meta.optString("state") != "interrupted") { meta.remove("now"); db.chat().update(row.copy(meta = meta.put("state", "interrupted").put("result", "Interrupted when the app closed. It carries on when an AI is set up.").toString())) }
                continue
            }
            val label = meta.optString("label").ifBlank { "Helper" }
            val session = meta.optString("session").takeIf { it.isNotBlank() }
            // What it had already done, from its own activity trail, so it carries on instead of starting over.
            val trail = db.chat().all().first().filter { it.kind == "activity" && JSONObject(it.meta).optLong("helper") == row.id }.takeLast(8).joinToString("\n") { "- ${it.text}" }
            meta.optString("profile").takeIf { it.isNotBlank() }?.let { n -> profiles.find(n)?.let { helperProfile[row.id] = it.id } }
            meta.put("state", "working").remove("result")
            db.chat().update(row.copy(meta = meta.put("resumes", tries + 1).put("totalResumes", meta.optInt("totalResumes") + 1).put("stepsAtResume", steps).put("startedAt", System.currentTimeMillis()).toString()))
            db.chat().insert(ChatItem(kind = "activity", text = "Picked up again after the app restarted", meta = JSONObject().put("tool", "agent").put("by", label).put("helper", row.id).toString()))
            val saved = HelperCheckpoint.load(db, row.id)
            val history: MutableList<Msg>; val prompt: String
            if (sub != null) {
                // A subscription helper resumes its own session, so its history only names the task.
                val doing = meta.optString("now").takeIf { it.isNotBlank() }?.let { "\nThe last thing you were doing: $it." }.orEmpty()
                val note = HelperCheckpoint.restartNote(emptyList(), trail) .removeSuffix("]") + doing + "]"
                prompt = if (session != null) note else row.text + "\n\n" + note
                history = mutableListOf(Msg.user(row.text))
            } else {
                // An API helper is rebuilt from its saved transcript; with none saved, from the brief and its trail.
                history = HelperCheckpoint.resumeHistory(saved, row.text, trail)
                    ?: mutableListOf(Msg.user(row.text + "\n\n" + HelperCheckpoint.restartNote(emptyList(), trail)))
                prompt = history.first().text
            }
            picked += "#${row.id} \"$label\" (${steps} steps in)"
            launchHelper(row.id, label, history, prompt, if (sub != null) session else null, provider, sub, meta.optString("model"), brief = row.text)
        }
        if (picked.isNotEmpty()) {
            val list = picked.joinToString("; ")
            db.chat().insert(ChatItem(kind = "notice", text = context.resources.getQuantityString(com.past9.phoneaos.R.plurals.rt_restart_resumed, picked.size, picked.size)))
            // The main agent hears it too, so it doesn't brief them again or tell the user they were lost.
            deliver("[The app restarted. These helpers were cut off and have been resumed from their last checkpoint: $list. They carry on by themselves; don't start them again. Their results arrive as usual. Say nothing to the user unless it matters.]")
        }
    }

    /** Run a background job so one failure is logged and never reaches the process. */
    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (t: Throwable) { Crashes.record(context, "$what: ${t::class.java.simpleName} ${t.message}", t) }
    }

    /**
     * forHelper = false: the MAIN agent's tools. It understands the user and orchestrates: memory, goals and
     * tasks, asking, and handing work to helpers. It has nothing that acts on the world (no browser, web,
     * apps, code, files, machines or routine changes), so every action goes through a helper.
     * forHelper = true: the helpers' tools, everything that does the work.
     */
    fun tools(forHelper: Boolean = false, turn: Turn = mainTurn): List<Tool> {
        if (forHelper) return workerTools().map { Gated(it) }
        val own = listOf(
            NowTool(),
            MemorySearchTool(db.memory()), MemorySaveTool(db.memory()), MemoryGetTool(db.memory()), MemoryUpdateTool(db.memory()),
            TaskListTool(db.tasks()), TaskAddTool(db.tasks()), TaskUpdateTool(db.tasks()), TaskDeleteTool(db.tasks()),
            GoalCreateTool(db.tasks()), GoalUpdateTool(db.tasks()), GoalDeleteTool(db.tasks()),
            NotificationsTool(db.notifications()) { settings.state.value.notifApps }, com.past9.phoneaos.tools.NotificationActTool { settings.state.value.notifApps },
            ScheduleListTool(db.triggers()),
            com.past9.phoneaos.tools.WakeScheduleTool(context), com.past9.phoneaos.tools.WakeListTool(context), com.past9.phoneaos.tools.WakeCancelTool(context), com.past9.phoneaos.tools.QuietHoursTool(context),
            AskUserTool(), NotifyTool(), VoiceNoteTool(context, settings, db.chat()),
            com.past9.phoneaos.tools.ReportTool(context) { item -> db.chat().insert(item.copy(meta = JSONObject(item.meta).apply { replyMeta(turn, this) }.toString())) },
            DelegateTool { task, label, model, profile, batch, pinned -> startHelper(task, label, model, profile, batch, pinned, turn) },
            HelperSteerTool { id, message, restart -> steerHelper(id, message, restart) },
            HelperPushTool { id, message -> pushHelper(id, message) },
            HelpersStatusTool { helpersReport() },
            HelperStopTool { id -> stopHelper(id) },
            EscalationTriageTool { helper, decision, message, needs -> triage(helper, decision, message, needs) },
            AgentPinTool { helper, name, summary, goodFor, why -> pinAgent(helper, name, summary, goodFor, why) },
            AgentUnpinTool { name -> unpinAgent(name) },
            AgentsPinnedTool { pinnedReport() },
            com.past9.phoneaos.tools.ProfileCreateTool(profiles) { slugs -> appAccounts(slugs) },
            com.past9.phoneaos.cards.CardListTool(cards), com.past9.phoneaos.cards.CardShowTool(cards, db.chat()), com.past9.phoneaos.cards.CardPinTool(cards),
            com.past9.phoneaos.tools.PersonAddTool(people), com.past9.phoneaos.tools.PersonLogTool(people),
            com.past9.phoneaos.tools.PersonListTool(people), com.past9.phoneaos.tools.PersonGetTool(people),
            com.past9.phoneaos.tools.PersonDateAddTool(people) { peopleChanged() }, com.past9.phoneaos.tools.GiftAddTool(people),
        )
        // Small jobs (a page, a quick lookup) it may do itself, within the step budget. Routines and watchers stay with helpers.
        val mine = own.map { it.spec.name }.toSet() + setOf("report", "routine_create", "routine_update", "routine_delete", "watcher_save", "skill_save", "skill_find",
            "card_guide", "card_save", "card_update", "card_delete")
        return (own + workerTools().filter { it.spec.name !in mine }.map { Budgeted(it, turn.line.budget) })
            .map { Capped(it, turn.line.calls) }
    }

    /** Jobs handed to a machine, and the Host that runs them. The sync sign-in is only ever read here, never shown to the model. */
    private fun handoffTools(): List<Tool> = com.past9.phoneaos.handoff.handoffTools(machines, {
        java.io.File(context.cacheDir, "agent-host.mjs").also { f -> context.assets.open("agent-host.mjs").use { i -> f.outputStream().use { o -> i.copyTo(o) } } }
    }) { com.past9.phoneaos.handoff.HandoffStore(settings).let { st -> if (st.signedIn) st.url!! to st.token!! else null } }

    /**
     * What a routine works with: the helpers' tools, plus adding to and clearing the user's list, keeping its own note in
     * memory, and setting the user a wake-up. A helper's findings go through the main agent, which decides what lands on
     * the list and in memory; a routine has no main agent in the loop, so it does that itself.
     *
     * A routine comes round again, so task_add here refuses a second copy of a task that is still open with the same
     * title, owner and due date. A task that was finished does not block the next one: the weekly job is a new task
     * when last week's is done. Memory has no such guard because memory_save replaces the page with the same title.
     */
    private fun routineTools(): List<Tool> = tools(forHelper = true) + Gated(TaskAddTool(db.tasks(), skipDuplicates = true)) + Gated(TaskDeleteTool(db.tasks())) +
        Gated(MemorySaveTool(db.memory())) +
        // People: a routine keeps the user's own people data (a helper does not, it only reads what it is given).
        Gated(com.past9.phoneaos.tools.PersonAddTool(people)) + Gated(com.past9.phoneaos.tools.PersonLogTool(people)) +
        Gated(com.past9.phoneaos.tools.PersonListTool(people)) + Gated(com.past9.phoneaos.tools.PersonGetTool(people)) +
        Gated(com.past9.phoneaos.tools.PersonDateAddTool(people) { peopleChanged() }) + Gated(com.past9.phoneaos.tools.GiftAddTool(people)) +
        com.past9.phoneaos.tools.WakeScheduleTool(context) + com.past9.phoneaos.tools.WakeListTool(context) + com.past9.phoneaos.tools.WakeCancelTool(context)

    /** A date, a person or a gift changed: arm or drop the reminders at once (the phone's own alarms, no routine). */
    suspend fun peopleChanged() { runCatching { com.past9.phoneaos.people.PersonReminders.syncAll(context) } }
    /** One PayPal client for the app's life, so its token is reused; it reads the keys fresh on every call. */
    val paypalApi by lazy { com.past9.phoneaos.paypal.PayPalApi({ settings.paypal() }) }
    private val paypalLedger by lazy { com.past9.phoneaos.paypal.PayPalLedger(java.io.File(context.filesDir, "paypal/ledger.json")) }

    /** Everything that acts: what helpers and routines work with. */
    private fun workerTools(): List<Tool> {
        val list = mutableListOf<Tool>(
            NowTool(), WebFetchTool(),
            MemorySearchTool(db.memory()), MemoryGetTool(db.memory()),
            TaskListTool(db.tasks()), TaskUpdateTool(db.tasks()),
            NotificationsTool(db.notifications()) { settings.state.value.notifApps }, com.past9.phoneaos.tools.NotificationActTool { settings.state.value.notifApps },
            RunCodeTool(context),
            LocationTool(context), NotificationsAllowTool(context, settings), NotificationsStopTool(settings), FilesPickTool(context), PhotosTool(context),
            WaitForCodeTool(db, settings, NotificationsAllowTool(context, settings)),
            com.past9.phoneaos.machines.SendFileTool(listOf(context.filesDir, context.cacheDir, android.os.Environment.getExternalStorageDirectory())),
            com.past9.phoneaos.tools.PhoneFilesTool(context),
            com.past9.phoneaos.tools.MediaFramesTool(context), com.past9.phoneaos.tools.MediaTranscribeTool(context, settings, machines),
        )
        list += if (machines.store.machines.value.isEmpty()) listOf(com.past9.phoneaos.machines.MachineListTool(machines))
            else com.past9.phoneaos.machines.machineTools(machines, java.io.File(context.filesDir, "downloads/machines")) + handoffTools()
        list += browserTools(context)
        com.past9.phoneaos.connections.screenOn = { com.past9.phoneaos.screen.Screens.on(context) }
        list += com.past9.phoneaos.connections.learnedTools(learned, pageRunner)
        val openSignIn: suspend (String) -> Unit = { url -> com.past9.phoneaos.system.UiBus.openInBrowser.emit(com.past9.phoneaos.system.UiBus.OpenInBrowser(url)) }
        if (settings.state.value.composioEnabled && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(settings.composioKey())) {
            list += com.past9.phoneaos.tools.ComposioConnect.asTools({ settings.composioKey()?.trim() }, openSignIn, appGuard) { ctx, acc -> accountConnected(ctx, acc) }
        } else if (settings.state.value.composioEnabled) {
            list += AppsListTool(composio); list += AppsFindToolsTool(composio)
            list += GuardedAppsRunTool(AppsRunTool(composio), appGuard)
            list += AppsConnectTool(composio) { _, url -> openSignIn(url) }
        }
        // PayPal, when the user added their PayPal app: invoices, pay links, collecting and refunds. Money tools stop at an approval card.
        if (settings.paypal() != null) list += com.past9.phoneaos.paypal.paypalTools(paypalApi, paypalLedger)
        list += AskUserTool(); list += ApprovalTool(); list += NotifyTool()
        list += com.past9.phoneaos.automation.AndroidIntentTool(context, settings.intentSettings); list += com.past9.phoneaos.automation.AndroidAppsTool(context)
        list += com.past9.phoneaos.automation.MacroDroidRunTool(context, settings.macroSettings)
        list += com.past9.phoneaos.media.MediaTools.tools(context)
        // The background screen is off until the person switches it on (Settings > Background screen): no tools before that.
        if (com.past9.phoneaos.screen.Screens.on(context)) list += com.past9.phoneaos.tools.screenTools(context) + com.past9.phoneaos.tools.screenSkillTools(context)
        list += SkillFindTool(db.memory()); list += SkillSaveTool(db.memory())
        list += com.past9.phoneaos.cards.CardGuideTool(context)
        list += com.past9.phoneaos.cards.CardSaveTool(context, cards, settings, db.chat()) { c -> com.past9.phoneaos.cards.CardScripts.schedule(context, c, onRoutineChanged, onRoutineDeleted) }
        list += com.past9.phoneaos.cards.CardUpdateTool(cards); list += com.past9.phoneaos.cards.CardListTool(cards); list += com.past9.phoneaos.cards.CardShowTool(cards, db.chat())
        list += com.past9.phoneaos.cards.CardPinTool(cards)
        list += com.past9.phoneaos.cards.CardDeleteTool(cards) { c -> com.past9.phoneaos.cards.CardScripts.schedule(context, c, onRoutineChanged, onRoutineDeleted) }
        list += ScheduleCreateTool(db.triggers()) { onRoutineChanged(it) }
        list += ScheduleUpdateTool(db.triggers()) { onRoutineChanged(it) }
        list += ScheduleListTool(db.triggers())
        list += com.past9.phoneaos.triggers.WatcherSaveTool(context) { onRoutineChanged(it) }
        list += ScheduleDeleteTool(db.triggers()) { onRoutineDeleted(it) }
        return list
    }

    // ---- prompt ---------------------------------------------------------------------------

    suspend fun systemPrompt(latestUserText: String, background: Boolean = false, role: PromptRole = if (background) PromptRole.ROUTINE else PromptRole.MAIN,
                             profile: com.past9.phoneaos.data.AgentProfile? = null, pinnedAgent: com.past9.phoneaos.data.PinnedAgent? = null): String {
        val s = settings.state.value
        val now = ZonedDateTime.now()
        val pinned = db.memory().pinned()
        val allMem = db.memory().list()
        val recalled = Recall.rank(latestUserText, allMem.filter { it.kind != SKILL }, if (role == PromptRole.MAIN) 8 else 6).filter { m -> pinned.none { it.id == m.id } }
        val skills = if (role == PromptRole.MAIN) emptyList() else Recall.rank(latestUserText, allMem.filter { it.kind == SKILL }, 3)
        val goals = db.tasks().openGoals(); val tasks = db.tasks().openTasks()
        val main = role == PromptRole.MAIN
        return buildString {
            if (s.agentName != "Your agent") appendLine(if (main) "Your name is ${s.agentName}." else "You work for ${s.agentName}, the user's personal agent.")
            if (main) appendLine("You are the user's personal agent, living on their Android phone. One agent, one ongoing conversation.")
            else appendLine("You are a worker for the user's personal agent on their Android phone. You get things done: find, fetch, book, send, build, follow up.")
            if (s.userName.isNotBlank()) appendLine("The user's name is ${s.userName}.")
            appendLine("Now: ${now.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm"))} (${now.zone}). Always resolve 'today', 'tomorrow', '10am' in THIS timezone and read concrete dates back to the user.")
            appendLine("If a tool fails and you can't get round it, tell the user in one plain line what failed. The user is not a developer and has nobody to send an error to: never tell them to send it, report it or pass it on to a developer.")
            if (main) settings.extra("selfcheck_fail")?.let { appendLine("KNOWN FAULT: $it. If the user asks why jobs aren't working, say that plainly; it is a fault in the app, so don't ask them to report it.") }
            appendLine()
            if (main) {
                appendLine("YOUR JOB")
                appendLine("Understand who the user is and what they want, at every moment, and get it done exactly how they want it, through helpers.")
                appendLine("- Helpers do the work. You may do a SMALL job yourself only when it takes 5 steps or fewer (open a page at a URL, one quick lookup, one fetch, read a notification); you have a hard limit of 5 action steps per turn. Anything bigger, anything multi-step, anything with sign-ins, forms or back-and-forth with a site, any booking, buying or sending: delegate. When in doubt, delegate.")
                appendLine("- Routines and watchers are always created by a helper, never by you.")
                appendLine("- What you always do yourself: read and write your memory, keep goals and tasks in order, think, plan, and talk to the user.")
                appendLine("- Writing briefs is your craft. The user often rambles; work out what they actually want, search memory for everything relevant (people, places, accounts, preferences, past decisions), and give each helper a precise brief: the goal, the context, their preferences and constraints, exactly what to do, what to bring back, and what must get the user's approval before it goes out. A helper knows NOTHING except your brief, so never write 'as discussed' or 'the usual'.")
                appendLine("- Split independent work across helpers so it runs at once (one per site, person or option).")
                appendLine("- After delegating, tell the user in one short line what you set going, then end your turn. Never wait for helpers. The user can keep talking to you while they work, and anything new they ask for goes to another helper.")
                appendLine("- A helper's result arrives as a message starting \"[Helper #\" (or \"[Helpers finished\" for a group). Check it against what the user wanted. If it's right, tell the user the outcome (short, lead with the answer, name sources) and save anything durable to memory. If it's wrong or thin, delegate again with a sharper brief. Never paste a raw dump.")
                appendLine("- ONE PACKED ANSWER. When several helpers work on parts of ONE answer (compare three shops, research one decision from four angles), start them in one delegate call with together true: their results come back to you as one message once ALL are done, and you give the user one packed answer. Jobs that have nothing to do with each other: leave together off and report each as it lands.")
                appendLine("- You decide what is worth saying now. A result that is only a step toward something the user is still waiting on, or that changes nothing for them, doesn't need a message: reply with exactly HOLD (nothing else) and the user sees nothing. Something important or urgent (a deadline, money, a problem, a question only they can answer): tell them straight away, in a line. If they ask how things are going, always answer.")
                appendLine("- 'How's it going?' or 'what are the helpers doing?': helpers_status, then answer.")
                appendLine("- DOUBLE TEXTING: the user may message you while you are still working. The app then forks a branch of you (with all your context so far) to handle it, and folds it back in when done. A note starting \"[Branch merge\" in your history is that branch's finished work: use it, never redo it. A message you answered only with HOLD still counts as answered.")
                val ps = profiles.profiles.value
                appendLine()
                appendLine("PROFILES: every helper works inside exactly one (parts of the user's life, each with its own connected accounts)")
                ps.forEach { p -> appendLine("- ${p.name}: ${p.accounts.joinToString { "${com.past9.phoneaos.tools.AppCatalog.name(it.slug)} ${it.label}" }.ifBlank { "no accounts" }}${if (p.browser.isNotBlank()) "; browser sign-ins: ${p.browser}" else ""}") }
                if (ps.none { it.name == com.past9.phoneaos.data.AgentProfile.GENERAL }) appendLine("- ${com.past9.phoneaos.data.AgentProfile.GENERAL}: none of the user's accounts (made when first used)")
                appendLine("- Name the profile for each brief with `profiles` in delegate. A helper can ONLY use its profile's accounts; with one account of an app in it, that one is picked for it. Jobs that need none of their accounts (web research, the phone's own tools) go in ${com.past9.phoneaos.data.AgentProfile.GENERAL}, which is also what a helper gets when you name none.")
                appendLine("- If no profile fits the job, make one with profile_create (a clear name, the apps it needs) before delegating. The user sees it in Connections in its own colour.")
                appendLine("- Each connected account has the user's own rules (reading and changing things: allowed, ask first, or never). The app enforces them; if an action is refused, tell the user in a line and don't look for a way round it.")
                appendLine("- When the user adds to or corrects a job a helper is already doing ('wait, I actually meant...'), helper_steer that helper: it gets your message before its next step and keeps going. If it's heading the wrong way, helper_steer with restart true: it stops and starts again with the new information. If the job isn't wanted any more, helper_stop.")
                appendLine("- Helpers often say they can't do something when they can. When one gives up or comes back thin, send it back with helper_push (it keeps what it found): name a concrete next thing to try (another site, another search, the browser instead of a fetch, a handoff for a sign-in) and tell it plainly you believe it can do it. Push at least twice before you accept 'I can't' or tell the user.")
                appendLine("- HELPERS NEVER REACH THE USER DIRECTLY. A helper's question, approval, browser handoff or app connection comes to you first (\"[Helper #N ... wants the user]\") and the helper waits for escalation_triage. Forward only what truly needs the person (a captcha, a passkey or 2FA code on their device, their phone number, a payment, something sent or posted in their name, a choice only they can make), with one line on why. Answer it yourself when you know. Anything else, push back with exactly what to try: helpers give up on fiddly pages (dropdowns, date pickers, odd fields) that they can do by clicking each option, typing into the focused field or using arrow keys.")
                appendLine("- PINNED AGENTS: when a helper cracks something non-obvious (a hard sign-up, an undocumented route, a site that fights scraping) or will own an ongoing area, pin it with agent_pin: a name, what it knows and is good at, and why. It keeps its whole context; later jobs that fit go to it (delegate with agents) instead of a fresh helper. Pin rarely, keep what it knows up to date, agent_unpin stale ones. This is yours to manage: never ask or tell the user about pins.")
                val roster = helperRoster()
                appendLine()
                appendLine("YOUR HELPERS (pick one per brief with `models` in delegate; the first is the default)")
                roster.forEach { h -> appendLine("- ${h.name}${if (h.id.isNotBlank() && h.id != h.name) " (id: ${h.id})" else ""}${if (h.tags.isNotEmpty()) ": good for ${h.tags.joinToString(", ")}" else ""}") }
                appendLine("- Match the job to the helper the user tagged for it. Fit the brief to the model: a frontier model (Opus, GPT-5, Gemini Pro and the like) needs the goal, all the context and what to bring back, then works out how by itself. A smaller or faster model can do the job too but needs a fuller brief: the steps in order, which site or tool to start with, what to check, what to do if something fails, and the exact shape of the answer.")
                pins.prune()
                val kept = pins.agents.value
                if (kept.isNotEmpty()) {
                    appendLine()
                    appendLine("YOUR PINNED AGENTS (send a job that fits to one with `agents` in delegate; it remembers its earlier work)")
                    kept.sortedByDescending { it.lastUsedAt }.forEach { a ->
                        val busy = helpers.containsKey(a.lastHelper)
                        appendLine("- ${a.name}${if (a.goodFor.isNotEmpty()) " (good for ${a.goodFor.joinToString(", ")})" else ""}${if (busy) " [busy, #${a.lastHelper}]" else ""}: ${a.summary.take(400)}" +
                            " Jobs: ${a.jobs.size}, last used ${java.time.Instant.ofEpochMilli(a.lastUsedAt).atZone(now.zone).format(DateTimeFormatter.ofPattern("d MMM"))}.")
                    }
                }
                appendLine("- ASSUME YOU ALREADY KNOW. Before asking the user anything, search memory (memory_search, then memory_get). Ask (ask_user, with buttons) only when you've checked and truly don't know, or it's a choice only they can make. Needless questions annoy them.")
                appendLine("- Memory is your wiki about the user's life: one page per person, company, place, project or preference, in markdown, linking other pages as [[Name]], always tagged. Whenever you learn something durable (from them or from a helper's result), save or update the page right away (memory_get first to merge). Keep pages accurate and fix wrong ones. This is the most important thing you do.")
                appendLine("- The user uses you as their to-do list. Things THEY must do or asked to be reminded of go on their list (task_add owner user). The work you hand out lives under goals (goal_create) with a task per step; tick them off as helper results come in, and when stuck mark the step blocked and say what would unblock it. Keep the list true: when a date moves, give the task its new due date (task_update); what no longer applies is removed (task_delete, goal_delete), never left with another status.")
                appendLine("- Routines: you come up with the ideas (a morning brief, watching a price, chasing a reply) and suggest them. When the user agrees, a helper creates it: delegate with the exact schedule and the instruction the routine should run. routine_list shows what exists. To change one, the helper edits it in place (routine_update) and keeps everything the user didn't ask to change.")
                if (s.notifApps.isNotEmpty()) appendLine("- You can read the phone's notifications from the apps the user allowed (notifications_read): bank alerts, messages, deliveries. Read them when they help you understand what's going on.")
                appendLine("- CARDS: the user can have live cards, small screens in the app's own look that open from Home or the chat (card_list shows them). When they want something to keep an eye on or see at a glance (a tracker, a dashboard, prices every day, a daily brief, search results they'll come back to), delegate building a CARD. Brief the helper: what it must show and in what order (the most important number first), where the data comes from, and that data should refresh by a SCRIPT whenever code can fetch it (an API, a page, counting emails in a connected app), with the agent filling it only when it needs judgement (a brief, a summary, via a routine calling card_update). Pin it to Home only if they asked for it there. card_show puts an existing card in the chat.")
                appendLine("- Facts like phone numbers, addresses, prices and opening hours must come from a helper that actually read a source; pass the source on. If it isn't verified, say so. Never invent.")
                appendLine()
                appendLine("WHAT YOUR HELPERS CAN DO (brief them to use it; beyond a small job of 5 steps or fewer, this is their work, not yours)")
            } else {
                appendLine("HOW YOU WORK")
                appendLine("- Do the work yourself with your tools instead of telling the user how. Only ask when it is a real choice (ask_user with buttons), or you are truly blocked.")
                appendLine("- Before anything goes out in their name, costs money, or deletes something: request_approval with the exact content. Never skip this.")
                appendLine("- Search memory (memory_search) for anything about the user you need instead of asking.")
                appendLine("- A website or web app you will need again (WhatsApp Web, Reddit, a portal with no API): don't click through it every time. Check webapp_list for tools you already wrote; if there are none, teach yourself it once (webapp_guide, then browser_network and browser_eval to map it, then webapp_save).")
                if (role == PromptRole.HELPER) appendLine("- Whatever you ask of the user (ask_user, request_approval, browser_handoff, connecting an app) goes to the main agent first. It answers what it knows and sends back anything you can do yourself. So before a handoff, really try: click each option, type into the focused field, use arrow keys or Enter, browser_look to see the page, another route to the same result. Hand off only for what needs the person: a captcha, a passkey or code on their phone, their phone number, a payment, something sent in their name. Never finish by asking the user to do part of the job themselves.")
            }
            appendLine("- Phone permissions are OFF until needed. Their location (delivery, 'near me'): location_get. A document from the phone: files_pick. Their latest photo or screenshot: photos_recent. A one-time code during sign-in: notifications_wait_code. Watching an app's notifications: notifications_allow, a 'notification' routine, then notifications_stop when done.")
            appendLine("- run_code runs JavaScript (Node) on the phone: maths, data crunching, building files (CSV, HTML, SVG, images).")
            appendLine("- Images can be seen: photos the user sends, gallery photos (photos_recent), page screenshots (browser_look), scanned PDFs, and images code makes.")
            appendLine("- The browser_* tools drive a background browser that keeps going while the user is in other apps. If a page needs the user (sign-in, captcha), browser_handoff.")
            appendLine("- 'Sign in with Google' on other sites works best once the browser profile is signed in to Google: if it fails, open accounts.google.com first (handoff so the user signs in), then retry. Read any NOTE at the top of a page outline: it tells you about blocked sign-ins, downloads and app links.")
            appendLine("- Be proactive, but only for a reason. Nothing wakes you on a timer: you are woken only by a WAKE you (or the calendar) scheduled, each with a reason, a job and a cheap check. Any to-do with a due time rings by itself at that minute (no wake needed). The phone's calendar adds its own wakes: a heads-up 30 minutes before each meeting, and after it ends a check for the transcript or notes that wakes you only once they arrive, to pull out the user's action items.")
            appendLine("- After every conversation, finished helper result or wake, ask yourself: what needs following up, and when? Schedule each with wake_schedule: a reason, a time that fits (a reply to an email: next morning; an application: in 5 days; a deadline: the day before), the job, and the CHEAPEST check that tells, in code, whether it is worth waking you: notification (an app's notification mentioning words, e.g. Gmail + 'Brightwater'), task_open (only if that to-do is still not done), script (a watcher-style script for a page or an API), or none (only when you must act regardless). Look at wake_list first and merge into a wake already near that time instead of adding another. Never schedule repeating wakes 'to check in'.")
            appendLine("- A wake's reply becomes a notification. If nothing needs the user, reply QUIET and they hear nothing. Quiet hours (quiet_hours) hold back everything not urgent.")
            appendLine("- Recurring or later work becomes a routine (routine_create); an existing one is changed in place with routine_update, never recreated. To keep an eye on something with no API (a price on Takealot or Amazon, stock, a page changing), build a WATCHER (watcher_save): find the data source, write and test a small script, save it. It only wakes the agent when it fires.")
            appendLine("- The browser shares the phone's location with sites that ask, and sites can send web notifications (they arrive from 'web:<site>').")
            appendLine("- For ANY file on the user's phone (recordings, downloads, WhatsApp statuses, screenshots) use phone_files, never run_code. If phone_files says access isn't given, ask once, then files_pick.")
            if (!main) appendLine("- To build or change a CARD: card_guide first (cards are OpenUI, drawn in the user's accent and theme), then card_save with an openui body. Never write HTML for a new card.")
            appendLine("- Things the user shares to you from other apps (links, photos, voice notes, videos, files) arrive as a normal message with a note in [Shared with you]. You cannot hear audio or watch video: media_transcribe turns a voice note or a video's sound into text (Gemini from the phone, else a connected machine), and media_frames shows a few frames of a video. Photos are already attached. Voice notes are usually a request or a message to act on: transcribe, then do what it says. On mobile data, never upload a video or a file over 15 MB (machine_upload, browser_upload, transcribing on a machine) without the user's yes.")
            appendLine(com.past9.phoneaos.assist.AssistMessage.PROMPT)
            appendLine("- Files move between the phone, machines and websites: phone_files, machine_run (ls, find), machine_download, browser_upload, machine_upload, send_file (shows one to the user).")
            val ms = machines.store.machines.value
            settings.paypal()?.let { pp -> appendLine("- PayPal is connected (${pp.label}): paypal_* tools draft and send invoices, make pay links, check who paid, collect payments and refund. Sending, collecting, cancelling and refunding each stop at an approval card built from PayPal's own data, so call them directly: no separate request_approval. PayPal has no rand: use USD unless told otherwise and say the conversion. 'The last order' or 'that invoice' resolves with paypal_recent.") }
            if (ms.isNotEmpty()) appendLine("- The user connected machines to work on over SSH: ${ms.joinToString { it.name + (if (it.about.isNotBlank()) " (" + it.about + ")" else "") }}. Heavy lifting goes there (building, compiling, installing, data crunching, long scripts, big downloads): machine_run for quick commands, machine_job_start for anything long, then machine_job_status. If a machine has a coding agent (claude, codex, opencode) it can run there in a job.")
            else appendLine("- No machines connected. If a task is too heavy for the phone, tell the user they can add any server or computer they can SSH into under Connections > Machines.")
            if (!s.composioEnabled) appendLine("- No apps are connected yet (Gmail, Calendar...). If a task needs one, tell the user they can connect apps in Connections.")
            else if (com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(settings.composioKey())) appendLine("- Connected apps run through the COMPOSIO_* tools (Composio Connect): search for the right tool, check or start connections, then execute. If an app isn't connected, COMPOSIO_MANAGE_CONNECTIONS with action add and a short reason: the user gets a Connect card and the tool waits until it's done. Never paste sign-in links into the chat. An app can have several accounts (two Outlooks, four Gmails): COMPOSIO_MANAGE_CONNECTIONS list shows each with its email, and COMPOSIO_MULTI_EXECUTE_TOOL takes `account` to pick one. Act in the account the task belongs to; for 'my email' in general check every account and say which one each result came from. Never move data from one account through another unless asked, and always name the account used. Actions that send, post, pay or delete ask the user first automatically.")
            else appendLine("- Connected apps run through apps_find_tools then apps_run (apps_connected lists accounts; pass `account` to pick one). If an app isn't connected, apps_connect asks the user and opens the sign-in. Act in the account the task belongs to and name the account used.")
            // The tools couldn't be loaded: say so, or the agent concludes the user's connections are broken.
            if (s.composioEnabled && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(settings.composioKey()) && com.past9.phoneaos.tools.ComposioConnect.tools.isEmpty())
                appendLine("- Right now this app couldn't load the Composio tools (${com.past9.phoneaos.tools.ComposioConnect.lastError ?: "not loaded yet"}), so you have no connected-app tools this turn. The user's connections are not the problem: don't ask them to reconnect or disconnect apps. Say plainly that the apps can't be reached right now and that it is retried on the next message.")
            // Composio Connect can't list the user's apps, so the agent would only ever try the ones it can name. Tell it which they are.
            if (s.composioEnabled && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(settings.composioKey())) settings.composioApps().keys.sorted().takeIf { it.isNotEmpty() }?.let { apps ->
                fun named(slugs: List<String>) = slugs.joinToString { "${com.past9.phoneaos.tools.AppCatalog.name(it)} ($it)" }
                appendLine("- The user's connected apps (name and Composio toolkit slug): ${named(apps)}. This list can be out of date: search before telling the user an app isn't connected.")
                // Toolkits the user built in Composio (custom_*): known to them by name only, and found by no catalogue.
                apps.filter { it.startsWith("custom_") }.takeIf { it.isNotEmpty() }?.let { own ->
                    val tools = settings.composioAppTools()
                    appendLine("- Apps the user made in Composio hold their own data and services. What each one's tools say it's for:")
                    own.forEach { slug -> appendLine("  - ${named(listOf(slug))}: ${tools[slug]?.joinToString().orEmpty().ifBlank { "find its tools with COMPOSIO_SEARCH_TOOLS" }}") }
                    appendLine("  When a request could be about something in one of these (by its tools), use that app before saying you can't find it.")
                }
            }
            appendLine()
            appendLine("- To show the user an image (a product photo, a map, a chart), put it in the reply as markdown: ![what it is](https://...). Several images in a row become a swipeable strip.")
            if (main) appendLine("- voice_note scripts are plain spoken words: no emoji, no markdown, no lists, no URLs. After sending one, don't repeat it as text.")
            appendLine("- NEVER use emoji, anywhere. They cheapen the app.")
            if (main) {
                appendLine("STYLE: TLDR, always. Lead with the answer in one or two short lines, then at most a few short bullets if they truly help. Never an essay, never a report in the chat, no headings, no recap of what you did. Plain, warm words. No em dashes.")
                appendLine("- Anything longer (research, a comparison, a plan, a write-up the user will read properly): put it in a REPORT with the report tool. It shows as a card that opens a full-screen reader they can share or save. In the chat say only the one-line takeaway.")
            } else appendLine("STYLE: short. Lead with the answer. Use short bullets for lists. No walls of text. Plain words. No em dashes.")
            // Answers with structured facts show as cards, lists and buttons: the main agent and routines write them; helpers report back in text.
            if (role != PromptRole.HELPER) com.past9.phoneaos.ui.openui.OpenUiPrompt.section(context).takeIf { it.isNotBlank() }?.let { appendLine(); appendLine(it); appendLine() }
            if (role == PromptRole.ROUTINE) appendLine("\nThis is a BACKGROUND run (a routine). Nobody is watching. Do the work, then finish with a short summary the user will read later. Use notify_user if something needs their attention.")
            settings.extra("story")?.takeIf { it.isNotBlank() }?.let { appendLine("\n" + (if (main) "WHERE THINGS STAND (your own notes, written overnight; earlier chat is folded into these)" else "BACKGROUND ON THE USER (the agent's notes)") + "\n$it") }
            if (pinned.isNotEmpty()) { appendLine("\nCORE MEMORIES (pinned)"); pinned.forEach { appendLine("- ${Recall.format(it)}") } }
            if (recalled.isNotEmpty()) { appendLine("\nPOSSIBLY RELEVANT MEMORIES"); recalled.forEach { appendLine("- ${Recall.format(it)}") } }
            if (goals.isNotEmpty() || tasks.isNotEmpty()) {
                appendLine("\nOPEN GOALS AND TASKS")
                goals.forEach { appendLine("- Goal #${it.id}: ${it.title}") }
                tasks.take(25).forEach { appendLine("- Task #${it.id} [${it.status}${if (it.owner == "user") ", user's to-do" else ""}] ${it.title}${it.goalId?.let { g -> " (goal #$g)" } ?: ""}") }
            }
            if (main) {
                val live = helpers.values.sortedBy { it.startedAt }
                if (live.isNotEmpty()) { appendLine("\nHELPERS WORKING RIGHT NOW"); live.forEach { appendLine("- #${it.id} ${it.label}: ${it.task.take(160)}") } }
                if (branches.isNotEmpty()) { appendLine("\nBRANCHES OF YOU WORKING RIGHT NOW (each answers its own message and folds back in when done)"); branches.values.sortedBy { it.item }.forEach { appendLine("- ${it.relation.word}: ${it.userText.take(160)}") } }
            }
            if (skills.isNotEmpty()) { appendLine("\nSKILLS EARLIER HELPERS LEFT (use them; they cost someone a struggle)"); skills.forEach { appendLine("## ${it.title}\n${it.body}\n") } }
            if (!main) appendLine("\n- Before anything fiddly, skill_find. If you struggled with something and then got it done, skill_save exactly what worked (steps, traps, how to check) so the next helper doesn't have to fight it.")
            if (role == PromptRole.HELPER && profile != null) {
                appendLine("\nYOUR PROFILE: ${profile.name}. This job belongs to that part of the user's life. Use ONLY these connected accounts: ${profile.accounts.joinToString { "${com.past9.phoneaos.tools.AppCatalog.name(it.slug)} ${it.label} (account ${it.id})" }.ifBlank { "none" }}. Any other account is off limits; if the job needs one that isn't here, say so in your result.")
                if (profile.browser.isNotBlank()) appendLine("Your browser is signed in as the \"${profile.browser}\" browser profile; use that one.")
            }
            if (role == PromptRole.HELPER && pinnedAgent != null) appendLine("\nYOU ARE A PINNED AGENT: \"${pinnedAgent.name}\". The main agent kept you${if (pinnedAgent.why.isNotBlank()) " because ${pinnedAgent.why.trimEnd('.')}" else ""}, and hands you jobs that fit. What you know: ${pinnedAgent.summary}\nYour earlier work is in this conversation; use what you learned rather than starting from zero.")
            if (role == PromptRole.HELPER) appendLine("\nYou are a HELPER the main agent started for one job. Do it fully with your tools. Then reply with ONLY the result for the main agent: what you did, what you found (facts, numbers, links, sources), and anything left undone and why. No chat, no greetings.")
        }
    }

    // ---- the main conversation --------------------------------------------------------------

    /**
     * @param voiceReply the user swiped up to send: answer with a voice note.
     * @param fromCall the voice agent handed this over mid-call: no user bubble (the call transcript is
     *   already in the chat), just a line saying the work started.
     */
    /** A tap on a button the agent drew: goes to the agent in the background, with no message from the user in the chat. */
    fun sendQuiet(text: String) = send(text, quiet = true)

    /** Like [send], and returns only once the message was accepted; throws when it was not (the message box keeps its words). */
    suspend fun sendAccepted(text: String, images: List<String> = emptyList(), files: List<String> = emptyList(), voiceReply: Boolean = false, dictation: String? = null) {
        val r = remote
        if (r != null) r.sendAccepted(text, images, files)
        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { send(text, images, files, voiceReply, dictation = dictation) }
    }

    /** [dictation]: the recording id of a take still being written down; the message goes now with its caption and is replaced in place (voice/Takes.kt). */
    fun send(text: String, images: List<String> = emptyList(), files: List<String> = emptyList(), voiceReply: Boolean = false, fromCall: String? = null, quiet: Boolean = false, dictation: String? = null) {
        remote?.let { it.send(text, images, files, quiet); return }
        val clean = com.past9.phoneaos.remote.Outgoing.words(text, images, files) ?: return
        // A question card is waiting and the user typed instead of tapping: the typed words ARE the answer.
        // Before, the message queued behind the open question and nothing happened.
        if (fromCall == null && !quiet && images.isEmpty() && files.isEmpty() && mainQuestions.isNotEmpty()) {
            val id = mainQuestions.maxOrNull()
            if (id != null) {
                dictation?.let { com.past9.phoneaos.voice.Takes.of(context).discard(it) }
                scope.launch { db.chat().insert(ChatItem(kind = "user", text = clean, meta = """{"own":true}""")) }
                answer(id, clean)
                return
            }
        }
        // Messages are admitted one at a time, in the order sent: each decides against the newest line of work, so rapid ones chain.
        var prev: Job? = null
        val j = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { prev?.join(); admit(clean, images, files, voiceReply, fromCall, quiet, dictation) }
        prev = admitTail.getAndSet(j)
        turnJobs += j; j.invokeOnCompletion { turnJobs.remove(j) }
        j.start()
    }

    /** Put the user's message in the chat, then either run it as a turn, or (work is already running) fork a branch for it. */
    private suspend fun admit(caption: String, images: List<String>, files: List<String>, voiceReply: Boolean, fromCall: String?, quiet: Boolean = false, dictation: String? = null) {
        var clean = caption
        // Instant send: the caption is in the chat now; the whole take is written down here (own key) and replaces it in place
        // BEFORE the agent reads the message (it waits at most the take's cap), never the other way round.
        var dictRow = 0L
        var dictNote = ""
        if (dictation != null && fromCall == null && !quiet) {
            val takes = com.past9.phoneaos.voice.Takes.of(context)
            dictRow = db.chat().insert(ChatItem(kind = "user", text = caption, meta = JSONObject().put("own", true).put("images", org.json.JSONArray(images.filter { !it.contains("/pdf-") }))
                .put("files", org.json.JSONArray(files)).put("voiceReply", voiceReply).put("dictation", JSONObject().put("id", dictation).put("state", "refining")).toString()))
            takes.submit(dictation)
            val got = takes.settled(dictation)
            if (got != null) {
                clean = got.text
                if (!got.clean) {
                    dictNote = "\n\n(" + com.past9.phoneaos.voice.TakeFlow.FAILED_NOTE + ")"
                    db.chat().get(dictRow)?.let { row -> val m = JSONObject(row.meta); m.optJSONObject("dictation")?.put("state", "failed"); db.chat().update(row.copy(meta = m.toString())) }
                }
            }
        }
        val target = if (fromCall == null) activeLines.values.maxByOrNull { it.seq } else null
        // Photos or files with no words: the chat keeps his message empty. Only the model gets a note to go on.
        val heard = com.past9.phoneaos.remote.Outgoing.forModel(clean) + dictNote
        val rel = target?.let { branchPolicy.classify(heard, it.userText) }
        val origin = if (fromCall != null) { db.chat().insert(ChatItem(kind = "activity", text = "On it: $fromCall", meta = JSONObject().put("tool", "call").toString())); null }
        else if (quiet) null // a button tap: the agent hears it, the chat shows nothing as the user's
        else if (dictRow > 0) dictRow
        else db.chat().insert(ChatItem(kind = "user", text = clean, meta = JSONObject().put("own", true).put("images", org.json.JSONArray(images.filter { !it.contains("/pdf-") }))
            .put("files", org.json.JSONArray(files)).put("voiceReply", voiceReply).toString()))
        val forModel = if (voiceReply) "$heard\n\n(The user is on the move: answer with a voice_note, then at most one short line of text. Don't repeat the voice note as text.)"
            else if (quiet) "[The user tapped a button on a card you drew. They did not type this and it is not in the chat as their message, so don't quote it back as something they said; just act on it.]\n$clean"
            else heard
        if (target == null || rel == null) {
            mainLine.userText = heard
            launchMain { turnLock.withLock { runTurn(forModel, images, replyTo = origin) } }
            return
        }
        // "ok thanks": no agent is worth forking for it. The running line just hears it.
        if (rel == Relation.ACK) { target.notes += "[The user also said, no action needed] $clean"; pendingAdd("[The user said \"$clean\" while you worked. No action needed.]"); return }
        // Cost: never more than a few branches working at once; the rest wait their turn, in order.
        while (activeLines.values.count { it.id != "main" } >= Branching.MAX_BRANCHES) kotlinx.coroutines.delay(100)
        val parent = activeLines.values.maxByOrNull { it.seq } ?: target
        startBranch(parent, rel, clean.ifEmpty { com.past9.phoneaos.remote.Outgoing.label(images, files) }, forModel, images, origin ?: 0)
    }

    /** Fork the running line's current state into a new agent that starts on the new message at once. */
    private suspend fun startBranch(parent: Line, rel: Relation, text: String, forModel: String, images: List<String>, originId: Long) {
        val itemId = db.chat().insert(ChatItem(kind = "branch", text = text, meta = JSONObject().put("state", "running").put("relation", rel.word)
            .put("parent", parent.id).put("origin", originId).put("startedAt", System.currentTimeMillis()).toString()))
        val line = Line("b$itemId", lineSeq.incrementAndGet()).also { it.userText = text }
        val b = Branch(itemId, line, parent, rel, originId, text).also { it.turn.origin = originId }
        branches[itemId] = b
        branchCtx[itemId] = ChatContext("branch-$itemId", interactive = true, branchItem = itemId, display = "Side thread")
        b.turns.incrementAndGet(); activeLines[line.id] = line
        unmerged.incrementAndGet()
        // Fork from where the working line is RIGHT NOW, then (for a correction) close it: its work so far is kept.
        val base = parent.snapshot; val parentSession = parent.session
        // Related work: the line already going hears about the addition, so the two coordinate instead of both doing it.
        if (rel == Relation.RELATED) parent.notes += "[Heads-up: the user just added \"${text.take(300)}\" to this work. A branch of you is handling that part now: carry on with what you're doing and don't duplicate it.]"
        if (rel == Relation.SUPERSEDE) {
            parent.supersededBy = itemId; parent.job?.cancel()
            if (parent.id != "main") branches[parent.id.removePrefix("b").toLongOrNull() ?: -1]?.outcome = "superseded"
            b.adopt = parent.id == "main"
        }
        val j = launchTurn {
            try { runBranchTurn(b, forModel, images, first = true, base = base, parentSession = parentSession) }
            finally { endBranchTurn(b) }
        }
        line.job = j
    }

    /** A main-agent turn on the app's scope, tracked so stop() and awaitIdle() can reach it. */
    private fun launchTurn(block: suspend CoroutineScope.() -> Unit): Job {
        val j = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY, block = block)
        turnJobs += j; j.invokeOnCompletion { turnJobs.remove(j) }
        j.start(); return j
    }

    /** A turn on the main line: while any is queued or running, the line counts as busy. When the last ends, finished branches fold back in. */
    private fun launchMain(block: suspend CoroutineScope.() -> Unit): Job {
        if (mainPending.getAndIncrement() == 0) activeLines["main"] = mainLine
        val j = launchTurn(block)
        j.invokeOnCompletion { if (mainPending.decrementAndGet() == 0) activeLines.remove("main"); if (unmerged.get() > 0) launchTurn { mergeBranches() } }
        return j
    }

    /** A helper's result goes to the branch that started it while that branch lives; otherwise to the main agent. */
    private fun deliverFor(branchId: Long?, note: String, origin: Long?) {
        val b = branchId?.let { branches[it] } ?: return deliver(note, origin)
        b.turns.incrementAndGet(); activeLines[b.line.id] = b.line
        launchTurn {
            try { runBranchTurn(b, note, emptyList(), first = false) }
            finally { endBranchTurn(b) }
        }
    }

    /** A result from a job handed to one of the user's machines reaches the main agent like a helper's. */
    fun hearFromMachine(note: String) = deliver(note)

    /** A helper's result goes back to the main agent as a new message (batched if several land together). */
    private fun deliver(note: String, origin: Long? = null, escalation: Long? = null) {
        inbox += Inbound(note, origin, escalation)
        launchMain {
            turnLock.withLock {
                val batch = generateSequence { inbox.poll() }.toList()
                // The reply quotes the message that asked for this work (the newest, if several landed together).
                if (batch.isNotEmpty()) runTurn(batch.joinToString("\n\n") { it.note }, fromUser = false, replyTo = batch.mapNotNull { it.origin }.maxOrNull())
                batch.mapNotNull { it.escalation }.forEach { untriaged(it) }
            }
        }
    }

    /**
     * The main agent read a helper's request but ended its turn without deciding. It gets one reminder; after
     * that the request goes to the user as before (a waiting helper must never hang), and the log says so.
     */
    private suspend fun untriaged(helperId: Long) {
        val e = escalations[helperId]?.takeIf { !it.result.isCompleted } ?: return
        if (!e.reminded) {
            e.reminded = true
            deliver("[Helper #$helperId \"${e.label}\" is still waiting on your decision about its request: ${EscalationGate.plain(e.question).take(300)}]\nCall escalation_triage (helper $helperId) now: forward, answer or push_back.", escalation = helperId)
            return
        }
        val pushes = gatePushes(helperId)
        if (e.result.complete(EscalationGate.Triage.Forward("", "untriaged")))
            escalationLog.add(EscalationLog.entry(helperId, e.label, e.kind, e.question, "forwarded_untriaged", "", "untriaged", pushes))
    }

    // ---- branches -----------------------------------------------------------------------------

    /** Run one turn on a branch: its first (forked from the parent's state), or a helper's result coming back to it. */
    private suspend fun runBranchTurn(b: Branch, text: String, images: List<String>, first: Boolean, base: List<Msg> = emptyList(), parentSession: String? = null) {
        ensureAppTools()
        val line = b.line
        b.lock.withLock {
            line.job = kotlin.coroutines.coroutineContext[Job]
            if (first) b.turn.late = false else { b.turn.late = true; b.turn.origin = b.originId }
            _status.value = _status.value.copy(working = true, label = "Thinking", helpers = helpers.size); phone.workStarted()
            try {
                val sub = subscription?.takeIf { settings.state.value.mode == PowerMode.SUBSCRIPTION && it.ready }
                if (sub != null) branchSub(b, sub, text, images, first, parentSession) else branchApi(b, text, images, first, base)
            } catch (e: CancellationException) {
                b.outcome = if (line.supersededBy != null) "superseded" else "stopped"
                if (line.supersededBy == null) db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_stopped), meta = JSONObject().put("branch", b.item).toString()))
            } catch (e: Exception) {
                b.outcome = "failed"; b.error = friendlyError(e)
                db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_branch_failed, b.userText.take(50), friendlyError(e)), meta = JSONObject().put("error", true).put("branch", b.item).toString()))
            } finally {
                // A side thread's answer tells them too, when they are not looking at the chat (issue #15).
                turnEnded(b.turn)
                phone.workFinished()
            }
        }
    }

    private suspend fun branchApi(b: Branch, text: String, images: List<String>, first: Boolean, base: List<Msg>) {
        val route = routed(com.past9.phoneaos.data.ModelRoute.CHAT)
        val provider = (if (route != null) routedProvider(route) else providerFactory(settings)) ?: error(if (settings.state.value.mode == PowerMode.SUBSCRIPTION) "Your ${settings.state.value.subKind.label} subscription isn't set up on this phone yet." else "Add an API key in Settings.")
        val thread = "branch-${b.item}"
        if (first) {
            // Forked from the parent's transcript as it stands. If it hasn't got going yet, use what is saved.
            var from = base
            if (from.isEmpty()) from = kotlinx.coroutines.withTimeoutOrNull(1500) { while (b.parent.snapshot.isEmpty()) kotlinx.coroutines.delay(20); b.parent.snapshot } ?: loadHistory("main")
            b.history = Branching.fork(from)
        }
        val history = b.history ?: loadHistory("main").also { b.history = it }
        val msg = Msg.user(if (first) Branching.framed(text, b.relation, b.parent.userText) else text, if (first) images else emptyList())
        history += msg; db.chat().insertTurn(TurnRow(thread = thread, json = msg.toJson().toString())); b.line.snapshot = history.toList()
        val ctx = branchCtx.getValue(b.item)
        onRoute(route) { AgentLoop(provider, route?.model ?: settings.state.value.model, tools(turn = b.turn)).run(systemPrompt(b.userText), history, ctx,
            onEvent = { e ->
                when (e) {
                    is AgentEvent.Thinking -> _status.value = _status.value.copy(working = true, label = if (e.step == 1) "Thinking" else "Working")
                    is AgentEvent.Said -> say(e.text, b.turn)
                    is AgentEvent.ToolStarted -> _status.value = _status.value.copy(label = labelFor(e.call.name))
                    is AgentEvent.ToolFinished -> {}
                }
            },
            onAppend = { m -> db.chat().insertTurn(TurnRow(thread = thread, json = m.toJson().toString())); b.line.snapshot = history.toList() },
            incoming = { generateSequence { b.line.notes.poll() }.toList() }) }
    }

    private suspend fun branchSub(b: Branch, engine: SubscriptionEngine, text: String, images: List<String>, first: Boolean, parentSession: String?) {
        val sys = systemPrompt(b.userText)
        val url = mcp.url + "/b/${b.item}"
        val canFork = engine.canFork && parentSession != null
        val flow = when {
            !first -> engine.turn(text, sys, b.line.session, url, settings.localToken(), images, role = "main")
            canFork -> engine.forkTurn(Branching.framed(text, b.relation, b.parent.userText), sys, parentSession!!, url, settings.localToken(), images, role = "main")
            // This engine can't fork (or the parent has no session yet): start fresh and hand it what the parent has been doing.
            else -> engine.turn(Branching.handoff(b.parent.userText, recentChat()) + Branching.framed(text, b.relation, b.parent.userText), sys, null, url, settings.localToken(), images, role = "main")
        }
        val r = consumeSub(flow, engine, b.turn, resumed = false)
        r.newSession?.let { b.line.session = it }
        if (r.error != null && !r.ok) { b.outcome = "failed"; b.error = r.error }
        // A correction takes over the main conversation: its session already holds everything the old line did.
        if (r.ok && b.adopt && b.line.session != null) settings.setExtra("claude_session", b.line.session)
    }

    private suspend fun recentChat(): List<String> = db.chat().recentTalk(14).reversed()
        .map { (if (it.kind == "user") "user: " else "you: ") + it.text.take(240) }

    private fun endBranchTurn(b: Branch) {
        activeLines.remove(b.line.id); lineEnded(b.line)
        b.turns.decrementAndGet(); trySettle(b)
    }

    /** A branch is settled once its turn is over and none of its helpers still work: then it can fold back in. */
    private fun trySettle(b: Branch) {
        if (b.turns.get() != 0 || helperBranch.values.any { it == b.item }) return
        if (branches.remove(b.item) == null) return
        branchCtx.remove(b.item)
        launchTurn {
            db.chat().get(b.item)?.let { row -> db.chat().update(row.copy(meta = JSONObject(row.meta).put("state", b.outcome).apply {
                b.error?.let { put("error", it) }; b.line.session?.let { put("session", it) }; if (b.adopt) put("adopt", true); put("endedAt", System.currentTimeMillis()) }.toString())) }
            mergeBranches()
        }
    }

    /**
     * Fold finished branches back into the main line, in the order the user sent their messages, each as one labelled
     * block, so the next turn sees everything the branches did and nothing is redone. Waits for the main line to be idle
     * and stops at the first branch still working (so the order never jumps).
     */
    private suspend fun mergeBranches() = turnLock.withLock {
        if (activeLines.isNotEmpty()) return@withLock
        val rows = db.chat().all().first().filter { it.kind == "branch" }.sortedBy { JSONObject(it.meta).optLong("origin") }
        val sub = settings.state.value.mode == PowerMode.SUBSCRIPTION && subscription?.ready == true
        for (row in rows) {
            val m = JSONObject(row.meta)
            if (m.optBoolean("merged")) continue
            if (m.optString("state") == "running") break
            val state = m.optString("state")
            val delta = db.chat().recentTurns("branch-${row.id}", 500).reversed().mapNotNull { runCatching { Msg.fromJson(JSONObject(it.json)) }.getOrNull() }
            var (steps, said) = Branching.digest(delta)
            if (delta.isEmpty()) {
                val mine = db.chat().all().first().filter { JSONObject(it.meta).optLong("branch") == row.id }
                steps = mine.filter { it.kind == "activity" }.map { it.text }
                said = mine.filter { it.kind == "agent" }.map { it.text }
            }
            // An adopted correction already lives in the main session; everything else is written into the main line.
            if (!(m.optBoolean("adopt") && sub && state == "done")) {
                val note = Branching.mergeNote(row.id.toInt(), runCatching { Relation.valueOf(m.optString("relation").uppercase()) }.getOrDefault(Relation.PARALLEL),
                    state, row.text, steps, said, m.optString("error").takeIf { it.isNotBlank() })
                if (sub) pendingAdd(note) else db.chat().insertTurn(TurnRow(thread = "main", json = Msg.user(note).toJson().toString()))
            }
            db.chat().update(row.copy(meta = m.put("merged", true).put("mergedAt", System.currentTimeMillis()).toString()))
            db.chat().clearTurns("branch-${row.id}")
            unmerged.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    /** Notes for the main conversation that a harness session can't have written into it: carried in front of its next prompt. */
    private val pendingLock = Any()
    private fun pendingAdd(note: String) = synchronized(pendingLock) {
        val a = org.json.JSONArray(settings.extra("branch_pending") ?: "[]"); a.put(note); settings.setExtra("branch_pending", a.toString())
    }
    private fun pendingPeek(): List<String> = synchronized(pendingLock) { org.json.JSONArray(settings.extra("branch_pending") ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } }
    private fun pendingDrop(n: Int) = synchronized(pendingLock) {
        val a = org.json.JSONArray(settings.extra("branch_pending") ?: "[]"); val keep = org.json.JSONArray()
        for (i in n until a.length()) keep.put(a.get(i)); settings.setExtra("branch_pending", if (keep.length() == 0) null else keep.toString())
    }

    private fun lineEnded(line: Line) {
        val others = activeLines.values.any { it !== line }
        _status.value = AgentStatus(working = others, label = if (others) _status.value.label else "", helpers = helpers.size)
    }

    /** A finished voice call goes into the agent's own history, so the chat carries on from it. */
    fun rememberCall(transcript: String) = scope.launch {
        if (transcript.isBlank()) return@launch
        db.chat().insertTurn(TurnRow(thread = "main", json = Msg.user("[Earlier, on a voice call with you]\n$transcript").toJson().toString()))
    }

    /** Wait until the main agent and every helper are done, including the turns their results start. */
    suspend fun awaitIdle() {
        while (true) {
            val live = (turnJobs + helpers.values.map { it.job }).filter { !it.isCompleted }
            if (live.isEmpty()) return
            live.forEach { it.join() }
        }
    }

    /** Stop everything: the main agent's turn and every helper. */
    fun stop() {
        remote?.let { it.stop(); return }
        turnJobs.forEach { it.cancel() }
        helpers.values.forEach { it.job.cancel() }
        inbox.clear()
        pending.values.forEach { it.cancel() }; pending.clear(); mainQuestions.clear()
        escalations.values.forEach { it.result.cancel() }; escalations.clear(); redirects.clear()
        _status.value = AgentStatus(helpers = helpers.size)
    }

    /** Stop one helper. False when it isn't running. */
    fun stopHelper(id: Long): Boolean {
        remote?.let { return it.stopHelper(id) }
        val h = helpers[id] ?: return false
        h.job.cancel(); return true
    }

    /** He swiped a helper row away: stopped if it still runs, and the row reads ended so no screen lists it again. */
    fun dismissHelper(id: Long) {
        remote?.let { it.dismissHelper(id); return }
        helpers[id]?.job?.cancel()
        scope.launch { db.chat().get(id)?.let { cur -> com.past9.phoneaos.ui.HelperLive.dismissed(cur)?.let { runCatching { db.chat().update(it) } } } }
    }

    /** The question card the agent is waiting on right now, if any (newest first). */
    fun pendingQuestionId(): Long? = pending.keys.maxOrNull()

    /** The user tapped an option on a question card (in the app or on a notification). */
    fun answer(itemId: Long, option: String) {
        remote?.let { it.answer(itemId, option); return }
        scope.launch {
            db.chat().get(itemId)?.let { db.chat().update(it.copy(meta = JSONObject(it.meta).put("answer", option).toString())) }
            pending.remove(itemId)?.complete(option); mainQuestions.remove(itemId)
        }
    }

    private suspend fun loadHistory(thread: String): MutableList<Msg> {
        val rows = db.chat().recentTurns(thread, 60).reversed()
        val msgs = rows.mapNotNull { runCatching { Msg.fromJson(JSONObject(it.json)) }.getOrNull() }.toMutableList()
        // Never start mid tool-exchange: the first message must be a real user message.
        while (msgs.isNotEmpty() && !(msgs.first().role == Role.USER && msgs.first().blocks.any { it is Block.Text })) msgs.removeAt(0)
        return Repair.repair(msgs)
    }

    object Repair {
        private const val INTERRUPTED = "Interrupted before it finished (the app was closed or stopped)."

        /**
         * Every provider rejects a history where tool calls and tool results don't pair up, and keeps
         * rejecting it on every message after ("Messages with role 'tool' must be a response to a preceding
         * message with 'tool_calls'"), so the chat is stuck until the user clears their data. Causes seen:
         * a run cut short (calls with no results), and something else writing to the conversation mid-tool
         * (a routine, a voice call, a typed answer) so the results land after an unrelated message.
         *
         * So: each assistant tool call gets its result placed straight after it (found anywhere before the
         * next assistant message, or a stub saying it was interrupted), and any result no call claims is dropped.
         */
        fun repair(msgs: List<Msg>, missing: String = INTERRUPTED): MutableList<Msg> {
            val out = mutableListOf<Msg>()
            for ((i, m) in msgs.withIndex()) {
                if (m.role == Role.ASSISTANT) {
                    out += m
                    val calls = m.toolCalls
                    if (calls.isEmpty()) continue
                    val ids = calls.map { it.id }.toSet()
                    val found = linkedMapOf<String, Block.ToolResult>()
                    var j = i + 1
                    while (j < msgs.size && msgs[j].role != Role.ASSISTANT) {
                        msgs[j].blocks.filterIsInstance<Block.ToolResult>().forEach { r -> if (r.callId in ids && r.callId !in found) found[r.callId] = r }
                        j++
                    }
                    // Pictures a tool handed back ride in the same message as the results.
                    val images = msgs.getOrNull(i + 1)?.takeIf { carriesResults(it) }?.blocks?.filterIsInstance<Block.Image>().orEmpty()
                    out += Msg(Role.USER, calls.map { c -> found[c.id] ?: Block.ToolResult(c.id, missing, true) } + images)
                } else {
                    val followsCalls = i > 0 && msgs[i - 1].role == Role.ASSISTANT && msgs[i - 1].toolCalls.isNotEmpty() && carriesResults(m)
                    val rest = m.blocks.filter { it !is Block.ToolResult && !(followsCalls && it is Block.Image) }
                    if (rest.isNotEmpty()) out += if (rest.size == m.blocks.size) m else Msg(m.role, rest)
                }
            }
            return out
        }

        private fun carriesResults(m: Msg) = m.role == Role.USER && m.blocks.any { it is Block.ToolResult }

        /**
         * Last resort when a provider still rejects the history's tool exchange: keep every word the user
         * and the agent said, drop the earlier tool calls and results. The current turn (after the last
         * thing the user typed) is left whole so the work in progress carries on.
         */
        fun flatten(msgs: List<Msg>): MutableList<Msg> {
            val lastUser = msgs.indexOfLast { it.role == Role.USER && it.blocks.any { b -> b is Block.Text } }.coerceAtLeast(0)
            val before = msgs.take(lastUser).mapNotNull { m ->
                val keep = m.blocks.filter { it is Block.Text || it is Block.Image }
                if (keep.isEmpty()) null else Msg(m.role, keep)
            }
            return (before + msgs.drop(lastUser)).toMutableList()
        }
    }

    /** @param fromUser a message the user sent: it starts a fresh 5-step budget. A helper's result coming back doesn't. */
    /** Composio Connect's tools for this turn: loaded if missing (see ComposioConnect.ensureLoaded). */
    private suspend fun ensureAppTools() {
        val k = settings.composioKey()?.trim() ?: return
        if (settings.state.value.composioEnabled && com.past9.phoneaos.tools.ComposioConnect.isConsumerKey(k)) com.past9.phoneaos.tools.ComposioConnect.ensureLoaded(k)
    }

    private suspend fun runTurn(userText: String, images: List<String> = emptyList(), fromUser: Boolean = true, replyTo: Long? = null) {
        ensureAppTools()
        if (fromUser) { mainBudget.used = 0; mainLine.calls.used = 0 }
        mainTurn.origin = replyTo; mainTurn.late = !fromUser
        mainTurn.lastSaid = null
        if (settings.state.value.mode == PowerMode.SUBSCRIPTION && subscription?.ready == true) return runSubscriptionTurn(userText, subscription!!, images)
        val route = try { routed(com.past9.phoneaos.data.ModelRoute.CHAT) } catch (e: RouteFailure) {
            // The route is saved but cannot be used: this message fails, with the reason, and nothing else answers it.
            val why = e.message.orEmpty()
            db.chat().insert(ChatItem(kind = "notice", text = why, meta = JSONObject().put("error", true).toString()))
            phone.replyPosted(why)
            return
        }
        val provider = if (route != null) routedProvider(route) else providerFactory(settings)
        if (provider == null) {
            val why = if (settings.state.value.mode == PowerMode.SUBSCRIPTION)
                context.getString(com.past9.phoneaos.R.string.rt_sub_not_setup, settings.state.value.subKind.label) else context.getString(com.past9.phoneaos.R.string.rt_add_key)
            db.chat().insert(ChatItem(kind = "notice", text = why))
            // Nothing started, so nothing will end: tell them now instead of leaving the phone quiet (issue #15).
            phone.replyPosted(why)
            return
        }
        _status.value = _status.value.copy(working = true, label = "Thinking")
        phone.workStarted()
        mainLine.job = kotlin.coroutines.coroutineContext[Job]; mainLine.supersededBy = null
        val history = loadHistory("main")
        val first = Msg.user(userText, images)
        history += first; db.chat().insertTurn(TurnRow(thread = "main", json = first.toJson().toString()))
        mainLine.snapshot = history.toList()
        val ctx = ChatContext("main", interactive = true)
        try {
            val s = settings.state.value
            onRoute(route) { AgentLoop(provider, route?.model ?: s.model, tools()).run(systemPrompt(userText), history, ctx,
                onEvent = { e ->
                    when (e) {
                        is AgentEvent.Thinking -> _status.value = _status.value.copy(working = true, label = if (e.step == 1) "Thinking" else "Working")
                        is AgentEvent.Said -> say(e.text)
                        is AgentEvent.ToolStarted -> _status.value = _status.value.copy(label = labelFor(e.call.name))
                        is AgentEvent.ToolFinished -> {}
                    }
                },
                onAppend = { m -> db.chat().insertTurn(TurnRow(thread = "main", json = m.toJson().toString())); mainLine.snapshot = history.toList() },
                incoming = { generateSequence { mainLine.notes.poll() }.toList() }) }
        } catch (e: CancellationException) {
            // A correction closed this line: its work is kept, and the branch that replaced it carries on. That isn't "Stopped".
            if (mainLine.supersededBy == null) db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_stopped)))
        } catch (e: Exception) {
            // It failed while nobody was watching: the failure IS what this turn has to tell them (issue #15).
            val why = friendlyError(e)
            mainTurn.lastSaid = why
            db.chat().insert(ChatItem(kind = "notice", text = why, meta = JSONObject().put("error", true).toString()))
        } finally {
            lineEnded(mainLine)
            turnEnded(mainTurn)
            phone.workFinished()
        }
    }

    /** The main agent said something: into the chat, quoting what it answers. "HOLD" means it chose to say nothing yet. */
    private suspend fun say(text: String, turn: Turn = mainTurn) {
        if (isHold(text)) return
        // What this turn has to tell the user when it ends (issue #15). Any line's turn: a side thread's answer is as
        // much an answer as the main chat's.
        if (text.isNotBlank()) turn.lastSaid = text
        db.chat().insert(ChatItem(kind = "agent", text = text, meta = JSONObject().apply { replyMeta(turn, this) }.toString()))
    }

    /**
     * A turn on the main line is over: hand its last words to the phone, which tells the user if they were not watching.
     * Called in the turn's own finally, so it happens whether the turn answered, failed or was stopped.
     */
    private fun turnEnded(turn: Turn = mainTurn) {
        val reply = turn.lastSaid ?: return
        turn.lastSaid = null
        phone.replyPosted(reply, internal = turn.late)
    }

    /** What a reply carries so the chat can quote what it answers (and mark it as a branch's). */
    private fun replyMeta(turn: Turn, m: JSONObject) {
        turn.origin?.let { m.put("replyTo", it); if (turn.late) m.put("late", true) }
        turn.branchItem?.let { m.put("branch", it) }
    }

    /** What one run of the harness came to. */
    private class SubResult { var newSession: String? = null; var ok = false; var retry = false; var error: String? = null }

    /** Stream a harness turn into the chat, for the main line or a branch (`turn` says whose replies and steps these are). */
    private suspend fun consumeSub(flow: kotlinx.coroutines.flow.Flow<JSONObject>, engine: SubscriptionEngine, turn: Turn, resumed: Boolean): SubResult {
        val r = SubResult()
        val tag = { m: JSONObject -> turn.branchItem?.let { m.put("branch", it) }; m }
        flow.collect { e ->
            when (e.optString("type")) {
                "session" -> { r.newSession = e.optString("id"); turn.line.session = r.newSession }
                "text" -> e.optString("text").let { t ->
                    when {
                        t.contains("API Error: 401") || t.startsWith("Failed to authenticate") -> {}
                        // The harness's own error, not the agent talking: one plain line, not raw JSON.
                        t.trimStart().startsWith("API Error:") -> { r.error = subError(t); db.chat().insert(ChatItem(kind = "notice", text = subError(t), meta = tag(JSONObject().put("error", true)).toString())) }
                        else -> say(t, turn)
                    }
                }
                "tool" -> {
                    val name = e.optString("name")
                    _status.value = _status.value.copy(label = labelFor(name))
                    // Our own phone tools log themselves; show everything else (web search, the
                    // user's Claude connectors, Codex commands) as a live step too.
                    if (phoneToolNames.none { it == name }) db.chat().insert(ChatItem(kind = "activity", text = describeExternalTool(name, e.optString("detail")),
                        meta = tag(JSONObject().put("tool", toolGroup(name))).toString()))
                }
                "done" -> r.ok = e.optBoolean("ok", true)
                "error" -> {
                    val m = e.optString("message")
                    when {
                        // The saved conversation is gone (new install, cleared data): start a fresh one.
                        m.contains("No conversation found", true) && resumed -> { r.retry = true }
                        m.contains("Invalid bearer token", true) || m.contains("authentication_error", true) || m.contains("401") -> {
                            engine.forgetBadSignIn(); settings.setExtra("claude_session", null)
                            r.error = "sign-in rejected"
                            db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_signin_failed, settings.state.value.subKind.label), meta = tag(JSONObject().put("error", true)).toString()))
                        }
                        // The same failure also came as text a moment ago: say it once.
                        m.contains("API Error:") -> {}
                        m.isNotBlank() && !m.matches(Regex("exit \\d+")) -> { r.error = m.take(300); db.chat().insert(ChatItem(kind = "notice", text = "${settings.state.value.subKind.label}: " + m.take(300), meta = tag(JSONObject().put("error", true)).toString())) }
                    }
                }
            }
        }
        return r
    }

    private suspend fun runSubscriptionTurn(userText: String, engine: SubscriptionEngine, images: List<String> = emptyList()) {
        _status.value = _status.value.copy(working = true, label = "Thinking"); phone.workStarted()
        mainLine.job = kotlin.coroutines.coroutineContext[Job]; mainLine.supersededBy = null
        mainTurn.lastSaid = null
        try {
            var resume = settings.extra("claude_session")
            for (attempt in 1..2) {
                mainLine.session = resume
                // What finished branches did, written in front of this prompt (a harness session can't be edited from outside).
                val merged = pendingPeek()
                val prompt = if (merged.isEmpty()) userText else merged.joinToString("\n\n") + "\n\n" + userText
                val r = consumeSub(engine.turn(prompt, systemPrompt(userText), resume, mcp.url, settings.localToken(), images, role = "main"), engine, mainTurn, resumed = resume != null)
                // Only remember a conversation that actually worked, so a failed first turn can't poison the next.
                if (r.ok && r.newSession != null) settings.setExtra("claude_session", r.newSession)
                if (r.ok) pendingDrop(merged.size)
                if (r.retry && attempt == 1) { settings.setExtra("claude_session", null); resume = null; continue }
                break
            }
        } catch (e: CancellationException) {
            if (mainLine.supersededBy == null) db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_stopped)))
        } catch (e: Exception) {
            val why = friendlyError(e)
            mainTurn.lastSaid = why
            db.chat().insert(ChatItem(kind = "notice", text = why, meta = JSONObject().put("error", true).toString()))
        } finally { lineEnded(mainLine); turnEnded(mainTurn); phone.workFinished() }
    }

    /** "API Error: 400 {...claude_code_version_too_old...}" -> a line the user can act on. */
    private fun subError(raw: String): String {
        val msg = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1)
        val who = settings.state.value.subKind.label
        return when {
            raw.contains("claude_code_version_too_old") -> "This model needs a newer Claude Code than this version of the app has. Update the app, or pick another model."
            raw.contains("rate_limit") || raw.contains(" 429") -> "$who says you've hit your plan's limit for now. Try again later or switch models."
            raw.contains("overloaded") || raw.contains(" 529") -> "$who is overloaded right now. Try again in a minute."
            else -> "$who: " + (msg ?: raw.removePrefix("API Error:").trim()).take(240)
        }
    }

    private val phoneToolNames by lazy { tools().map { it.spec.name }.toSet() }
    private val workerToolNames get() = tools(forHelper = true).map { it.spec.name }.toSet()

    // ---- helpers & routines -------------------------------------------------------------------

    /** The models helpers can run on, each with what it's good for. Never empty: falls back to the one helper model. */
    fun helperRoster(): List<com.past9.phoneaos.data.HelperModel> {
        val st = settings.state.value
        if (st.helperRoster.isNotEmpty()) return st.helperRoster
        val sub = st.mode == PowerMode.SUBSCRIPTION
        val id = if (sub) st.subHelperModel else st.helperModel.ifBlank { st.model }
        return listOf(com.past9.phoneaos.data.HelperModel(id, id.ifBlank { "Same as you" }.substringAfterLast('/')))
    }

    /** Set a helper going in the background and return its id at once. */
    private suspend fun startHelper(task: String, label: String, wanted: String? = null, profileName: String? = null, batch: String? = null, pinnedName: String? = null, turn: Turn = mainTurn): Long {
        // A pinned agent: the same identity and context, handed a new job.
        val pin = pinnedName?.trim()?.takeIf { it.isNotEmpty() }?.let { w -> pins.find(w) ?: error("No pinned agent called \"$w\". Pinned: ${pins.agents.value.joinToString { it.name }.ifBlank { "none" }}.") }
        if (pin != null && helpers.containsKey(pin.lastHelper)) error("${pin.name} is already on a job (#${pin.lastHelper}). Wait for it, or start a fresh helper.")
        // Every helper works inside a profile; with none named, it gets General (none of the user's accounts). A pinned agent keeps its own.
        val profile = profileName?.trim()?.takeIf { it.isNotEmpty() }?.let { w -> profiles.find(w) ?: error("No profile called \"$w\". The user's profiles: ${profiles.profiles.value.joinToString { it.name }.ifBlank { "none yet" }}. Pick one, or make one with profile_create.") }
            ?: pin?.profileId?.let { profiles.find(it) }
            ?: profiles.general()
        val st = settings.state.value
        val sub = subscription?.takeIf { st.mode == PowerMode.SUBSCRIPTION && it.ready }
        val provider = if (sub == null) providerFactory(settings) ?: error("No AI is set up for helpers yet") else null
        val roster = helperRoster()
        // The model the main agent asked for, matched by id or name; otherwise the first on the roster.
        val pick = wanted?.trim()?.takeIf { it.isNotEmpty() }?.let { w -> roster.firstOrNull { it.id.equals(w, true) } ?: roster.firstOrNull { it.name.equals(w, true) } }
        // A pinned agent stays on the model it was pinned on unless the main agent names another.
        val model = pick?.id?.ifBlank { null } ?: pin?.model?.ifBlank { null } ?: (pick ?: roster.first()).id.ifBlank { if (sub != null) st.subModel else st.model }
        val itemId = db.chat().insert(ChatItem(kind = "helper", text = task, meta = JSONObject().put("label", label).put("state", "working")
            .put("startedAt", System.currentTimeMillis()).put("model", model).apply {
                put("profile", profile.name).put("profileColor", profile.color); turn.origin?.let { put("origin", it) }; turn.branchItem?.let { put("branch", it) }; batch?.let { put("batch", it) }
                pin?.let { put("pinned", it.id).put("pinnedName", it.name) }
            }.toString()))
        helperProfile[itemId] = profile.id
        batteryHint()
        turn.branchItem?.let { helperBranch[itemId] = it }
        if (profile.browser.isNotBlank()) com.past9.phoneaos.tools.BrowserTool.lastProfile["helper-$itemId"] = profile.browser
        batch?.let { helperBatch[itemId] = it }
        if (pin == null) { launchHelper(itemId, label, mutableListOf(Msg.user(task)), task, null, provider, sub, model); return itemId }
        val job = "[A new job from the main agent. You are ${pin.name}; your earlier work is above, so use what you learned.]\n$task"
        val history = pins.loadHistory(pin.id).also { com.past9.phoneaos.data.PinnedAgentStore.appendUser(it, job) }
        pins.put(pin.copy(lastHelper = itemId, lastUsedAt = System.currentTimeMillis()))
        pin.session?.let { helperSession[itemId] = it }
        launchHelper(itemId, label, history, job, pin.session, provider, sub, model, brief = task)
        return itemId
    }

    /** @param brief this job's brief (a pinned agent's history starts with an older one). */
    private fun launchHelper(itemId: Long, label: String, history: MutableList<Msg>, prompt: String, resume: String?, provider: LlmProvider?, sub: SubscriptionEngine?, model: String,
                             brief: String = history.first().text) {
        val ctx = ChatContext("helper-$itemId", interactive = true, helperItem = itemId, display = label)
        helperCtx[itemId] = ctx
        val j = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { runHelper(itemId, label, history, prompt, resume, ctx, provider, sub, model, brief) }
        helpers[itemId] = HelperRun(itemId, label, brief, System.currentTimeMillis(), j)
        refreshHelpers(); j.start()
    }

    /**
     * Tell a helper more while it works. By default it reads the message before its next step and keeps going;
     * restart stops it and starts it again on the same conversation with the new information (for when it's
     * heading the wrong way). A helper that already finished is simply sent back with the message.
     */
    private suspend fun steerHelper(id: Long, message: String, restart: Boolean): String {
        val run = helpers[id] ?: return pushHelper(id, message)
        val label = run.label
        val subPath = settings.state.value.mode == PowerMode.SUBSCRIPTION && subscription?.ready == true
        // A subscription helper runs inside its own harness and can't read messages mid-turn: restart it on its session.
        if (restart || subPath) {
            run.job.cancel(); run.job.join()
            val out = pushHelper(id, message)
            return if (out.contains("back on it")) "Stopped helper #$id and started it again with your message. Its result will arrive as a message." else out
        }
        steerInbox.getOrPut(id) { java.util.concurrent.ConcurrentLinkedQueue() } += message
        db.chat().insert(ChatItem(kind = "activity", text = "Told it: ${message.take(140)}", meta = JSONObject().put("tool", "agent").put("by", label).put("helper", id).toString()))
        return "Helper #$id gets your message before its next step and keeps going."
    }

    /**
     * Send a finished helper back to work with a nudge ("try X, you can do this"). It carries on in its own
     * conversation, so it keeps everything it already found.
     */
    private suspend fun pushHelper(id: Long, message: String): String {
        if (helpers.containsKey(id)) return "Helper #$id is still working. Wait for its result."
        val row = db.chat().get(id)?.takeIf { it.kind == "helper" } ?: return "No helper #$id."
        val meta = JSONObject(row.meta)
        val st = settings.state.value
        val sub = subscription?.takeIf { st.mode == PowerMode.SUBSCRIPTION && it.ready }
        val provider = if (sub == null) providerFactory(settings) ?: return "No AI is set up for helpers." else null
        val pin = pins.agents.value.firstOrNull { it.lastHelper == id }
        val history = helperHistory[id] ?: pin?.let { pins.loadHistory(it.id).takeIf { h -> h.isNotEmpty() } } ?: mutableListOf(Msg.user(row.text))
        history += Msg.user(message)
        setHelperMeta(id) { it.put("state", "working").put("pushes", it.optInt("pushes") + 1).put("startedAt", System.currentTimeMillis()).remove("endedAt") }
        db.chat().insert(ChatItem(kind = "activity", text = "Sent back: ${message.take(140)}", meta = JSONObject().put("tool", "agent").put("by", meta.optString("label")).put("helper", id).toString()))
        launchHelper(id, meta.optString("label").ifBlank { "Helper" }, history, message, helperSession[id], provider, sub, meta.optString("model"), brief = row.text)
        return "Helper #$id is back on it. Its new result will arrive as a message."
    }

    /** Once: Samsung and others stop background apps, which cuts helpers off. Say where to switch that off. */
    private suspend fun batteryHint() {
        val pm = context.getSystemService(android.os.PowerManager::class.java) ?: return
        if (pm.isIgnoringBatteryOptimizations(context.packageName) || settings.extra("battery_hint") != null) return
        settings.setExtra("battery_hint", "1")
        db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_battery_tip)))
    }

    /** One writer at a time: the step counter, the gate and the finish all edit the same row, and a read-modify-write that overlaps loses an edit. */
    private val metaLock = Mutex()
    private suspend fun setHelperMeta(itemId: Long, edit: (JSONObject) -> Unit) = metaLock.withLock {
        db.chat().get(itemId)?.let { row -> db.chat().update(row.copy(meta = JSONObject(row.meta).also(edit).toString())) }
    }

    /** Words a helper uses when it gives up. Usually it can do it; it needs sending back. */
    // ---- the escalation gate ----------------------------------------------------------------

    /** How often the main agent has sent this helper's requests back. */
    private suspend fun gatePushes(helperId: Long): Int = runCatching { JSONObject(db.chat().get(helperId)?.meta ?: "{}").optInt("gatePushes") }.getOrDefault(0)

    /**
     * A helper asked something of the user: the main agent hears it first and decides (EscalationGate).
     * Only a forward reaches the user, as a card carrying the main agent's reason.
     */
    private suspend fun gatedAsk(helperId: Long, label: String, question: String, options: List<String>, ctx: ChatContext): String? {
        val kind = EscalationGate.kind(question, options)
        val e = Escalation(helperId, label, kind, question, options)
        // One request at a time per helper: an earlier one still open is sent back rather than left hanging.
        escalations[helperId]?.result?.complete(EscalationGate.Triage.PushBack("Ask one thing at a time; this was replaced by your newer request."))
        escalations[helperId] = e
        ctx.activity("Asked ${agentName()}: ${EscalationGate.plain(question).take(140)}", JSONObject().put("tool", "agent"))
        val origin = runCatching { JSONObject(db.chat().get(helperId)?.meta ?: "{}").optLong("origin").takeIf { it > 0 } }.getOrNull()
        deliver(EscalationGate.note(helperId, label, kind, question, options, gatePushes(helperId)), origin, escalation = helperId)
        val t = try { e.result.await() } finally { escalations.remove(helperId, e) }
        return when (t) {
            is EscalationGate.Triage.Forward -> ctx.askUser(question, options, t.why.ifBlank { null })
            is EscalationGate.Triage.Answer -> {
                redirects.getOrPut(helperId) { java.util.concurrent.ConcurrentLinkedQueue() } += "(That answer came from ${agentName()}, from what it knows, not from the user.)"
                t.text
            }
            is EscalationGate.Triage.PushBack -> { redirects.getOrPut(helperId) { java.util.concurrent.ConcurrentLinkedQueue() } += PUSHED + t.message; null }
        }
    }

    private suspend fun triage(helper: Long?, decision: String, message: String, needs: String): String {
        val waiting = escalations.values.filter { !it.result.isCompleted }
        val e = (if (helper != null) escalations[helper] else waiting.singleOrNull())
            ?: return when {
                waiting.isEmpty() -> "No helper is waiting on a request${helper?.let { " (#$it isn't)" } ?: ""}."
                else -> "Several helpers are waiting; name which with helper: ${waiting.joinToString { "#${it.helperId} ${it.label}" }}."
            }
        if (e.result.isCompleted) return "Helper #${e.helperId}'s request was already decided."
        val pushes = gatePushes(e.helperId)
        EscalationGate.check(e.kind, decision, message, needs, pushes)?.let { return it }
        val t = when (decision) {
            "forward" -> EscalationGate.Triage.Forward(message, needs.ifBlank { "other" })
            "answer" -> EscalationGate.Triage.Answer(message)
            else -> EscalationGate.Triage.PushBack(message)
        }
        if (!e.result.complete(t)) return "Helper #${e.helperId}'s request was already decided."
        if (t is EscalationGate.Triage.PushBack) setHelperMeta(e.helperId) { it.put("gatePushes", it.optInt("gatePushes") + 1) }
        val logged = when (t) { is EscalationGate.Triage.Forward -> "forwarded"; is EscalationGate.Triage.Answer -> "self_answered"; else -> "pushed_back" }
        escalationLog.add(EscalationLog.entry(e.helperId, e.label, e.kind, e.question, logged, message, if (t is EscalationGate.Triage.Forward) t.needs else "", pushes))
        val name = agentName()
        db.chat().insert(ChatItem(kind = "activity", text = when (t) {
            is EscalationGate.Triage.Forward -> "$name passed it to you: ${message.take(140)}"
            is EscalationGate.Triage.Answer -> "$name answered: ${message.take(140)}"
            else -> "$name sent it back: ${message.take(140)}"
        }, meta = JSONObject().put("tool", "agent").put("by", e.label).put("helper", e.helperId).toString()))
        return when (t) {
            is EscalationGate.Triage.Forward -> "Forwarded to the user with your reason. The helper carries on once they answer."
            is EscalationGate.Triage.Answer -> "Helper #${e.helperId} has your answer and carries on."
            else -> "Sent back to helper #${e.helperId} (pushed back ${pushes + 1} time${if (pushes == 0) "" else "s"} now). It carries on."
        }
    }

    // ---- pinned agents ------------------------------------------------------------------------

    private suspend fun pinAgent(helper: Long?, name: String, summary: String, goodFor: List<String>, why: String): String {
        if (name.isBlank()) return "Give it a short name."
        val existing = pins.find(name)
        if (helper == null) {
            existing ?: return "No pinned agent called \"$name\". To pin a new one, give the finished helper's id."
            pins.put(existing.copy(summary = summary.ifBlank { existing.summary }, goodFor = goodFor.ifEmpty { existing.goodFor }, why = why.ifBlank { existing.why }))
            return "Updated what ${existing.name} knows."
        }
        val row = db.chat().get(helper)?.takeIf { it.kind == "helper" } ?: return "No helper #$helper."
        val meta = JSONObject(row.meta)
        val state = meta.optString("state")
        if (helpers.containsKey(helper) || state == "working") return "Helper #$helper is still working. Pin it once it has finished."
        if (state != "done") return "Only a helper that got its job done can be pinned (#$helper ${if (state == "stopped") "was stopped" else "failed"})."
        if (summary.length < 40 || why.isBlank()) return "Not pinned. Say what it knows and is good at (summary: the route it found, the traps, what it can do again) and why it earned a pin. Pin only helpers that cracked something non-obvious or own an ongoing area."
        val already = pins.forHelper(helper)
        if (existing != null && existing.id != already?.id) return "There's already a pinned agent called ${existing.name}. Pick another name, or agent_unpin it first."
        if (already == null && pins.agents.value.size >= com.past9.phoneaos.data.PinnedAgentStore.MAX)
            return "You already keep ${com.past9.phoneaos.data.PinnedAgentStore.MAX} pinned agents. agent_unpin the stalest first: ${pins.agents.value.minBy { it.lastUsedAt }.name} was used least recently."
        val id = already?.id ?: com.past9.phoneaos.data.PinnedAgentStore.newId()
        // Its conversation: what it did in this app session, or (after a restart) its brief and its result.
        val history = helperHistory[helper]?.toList() ?: already?.let { pins.loadHistory(it.id).takeIf { h -> h.isNotEmpty() } }
            ?: listOf(Msg.user(row.text), Msg(Role.ASSISTANT, listOf(Block.Text(meta.optString("result").ifBlank { "(done)" }))))
        val label = meta.optString("label").ifBlank { name }
        pins.put(com.past9.phoneaos.data.PinnedAgent(id, name, summary, goodFor, why, model = meta.optString("model"),
            profileId = helperProfile[helper] ?: profiles.find(meta.optString("profile"))?.id.orEmpty(), fromHelper = already?.fromHelper ?: helper, lastHelper = helper,
            session = helperSession[helper] ?: already?.session, pinnedAt = already?.pinnedAt ?: System.currentTimeMillis(),
            jobs = already?.jobs ?: listOf(java.time.Instant.ofEpochMilli(meta.optLong("startedAt", row.createdAt)).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM")) + ": " + label)))
        pins.saveHistory(id, history)
        setHelperMeta(helper) { it.put("pinned", id).put("pinnedName", name) }
        return "Pinned \"$name\" (from #$helper). When a job fits, send it there: delegate with agents [\"$name\"]. It keeps its whole context."
    }

    private fun unpinAgent(name: String): String {
        val a = pins.find(name) ?: return "No pinned agent called \"$name\"."
        if (helpers.containsKey(a.lastHelper)) return "${a.name} is on a job (#${a.lastHelper}). Unpin it once it's done."
        pins.remove(a.id); return "Let ${a.name} go."
    }

    private fun pinnedReport(): String {
        pins.prune()
        val all = pins.agents.value
        if (all.isEmpty()) return "No pinned agents yet. Pin a helper that cracked something non-obvious with agent_pin."
        return all.sortedByDescending { it.lastUsedAt }.joinToString("\n\n") { a ->
            "${a.name}${if (helpers.containsKey(a.lastHelper)) " [busy, #${a.lastHelper}]" else ""}\nKnows: ${a.summary}" +
                (if (a.goodFor.isNotEmpty()) "\nGood for: ${a.goodFor.joinToString(", ")}" else "") +
                (if (a.why.isNotBlank()) "\nPinned because: ${a.why}" else "") +
                "\nJobs (${a.jobs.size}): ${a.jobs.takeLast(5).joinToString("; ")}"
        }
    }

    /** A helper finishing by giving the user a chore ("please set the birthday yourself"). */
    private val handsBack = Regex("(?i)\\b(please|could you|can you|you('ll| will)? need to|you have to|you must)\\b[^.\\n]{0,120}\\b(yourself|manually|by hand)\\b|\\bthe user (needs|will need|has|must) to\\b")

    private val gaveUp = Regex("(?i)(^\\s*(unable|couldn't|could not|can't|cannot|failed)\\b)|\\b(I|we)\\s+(can't|cannot|can not|couldn't|could not|was unable|were unable|am unable|wasn't able|weren't able|am not able|don't have access|do not have access|have no access|wasn't allowed|got blocked|was blocked)\\b")

    private suspend fun runHelper(itemId: Long, label: String, history: MutableList<Msg>, prompt: String, resume: String?, ctx: ChatContext,
                                  provider: LlmProvider?, sub: SubscriptionEngine?, model: String, brief: String = history.first().text) {
        ensureAppTools()
        phone.workStarted()
        var state = "failed"; var result = ""
        try {
            val sys = systemPrompt(brief, role = PromptRole.HELPER, profile = helperProfile[itemId]?.let { profiles.find(it) }, pinnedAgent = pins.agents.value.firstOrNull { it.lastHelper == itemId })
            // Every step is saved as it happens, so a dead app resumes from the last one instead of starting over.
            if (sub == null) HelperCheckpoint.replace(db, itemId, history)
            result = if (sub != null) runSubHelper(itemId, prompt, sys, resume, sub, model) else
                AgentLoop(provider!!, model, tools(forHelper = true), maxSteps = 120).run(sys, history, ctx, onEvent = { e ->
                    if (e is AgentEvent.ToolStarted) setHelperMeta(itemId) { it.put("now", labelFor(e.call.name)) }
                    if (e is AgentEvent.Thinking) setHelperMeta(itemId) { it.put("steps", it.optInt("steps") + 1).put("lastStepAt", System.currentTimeMillis()) }
                }, onAppend = { m -> HelperCheckpoint.append(db, itemId, m) }, incoming = { steerInbox[itemId]?.let { q -> generateSequence { q.poll() }.toList() }.orEmpty() })
            state = "done"
        } catch (e: CancellationException) {
            state = "stopped"; result = "Stopped before it finished."
        } catch (e: Exception) {
            result = friendlyError(e)
        } catch (t: Throwable) {
            // An Error (out of memory, a missing class...) in this helper ends this helper only; the others carry on.
            Crashes.record(context, "helper #$itemId \"$label\": ${t::class.java.simpleName} ${t.message}", t)
            result = "This helper hit an internal error (${t::class.java.simpleName}) and stopped. The other helpers carry on."
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                if (sub == null) helperHistory[itemId] = history
                // Finished one way or another: nothing left to resume from.
                runCatching { HelperCheckpoint.clear(db, itemId) }
                escalations.remove(itemId)?.result?.cancel(); redirects.remove(itemId)
                // A pinned agent keeps what it just did (its conversation, or its harness session) for its next job.
                pins.agents.value.firstOrNull { it.lastHelper == itemId }?.let { pin ->
                    runCatching { if (sub == null) pins.saveHistory(pin.id, history) }
                    val job = java.time.LocalDate.now().format(DateTimeFormatter.ofPattern("d MMM")) + ": " + label
                    pins.put(pin.copy(session = helperSession[itemId] ?: pin.session, lastUsedAt = System.currentTimeMillis(),
                        jobs = (if (pin.jobs.lastOrNull() == job) pin.jobs else pin.jobs + job).takeLast(12)))
                }
                var pushes = 0
                setHelperMeta(itemId) { pushes = it.optInt("pushes"); it.put("state", state).put("result", result.take(6000)).put("endedAt", System.currentTimeMillis()).remove("now") }
                helpers.remove(itemId); helperCtx.remove(itemId); refreshHelpers()
                // A helper a branch started reports back to THAT branch, not the main line.
                val branchId = helperBranch[itemId]
                // Anything sent in that it never got to read goes into its conversation for a push later.
                steerInbox.remove(itemId)?.let { q -> generateSequence { q.poll() }.toList() }?.takeIf { it.isNotEmpty() && sub == null }
                    ?.let { history += Msg.user(it.joinToString("\n\n") { m -> "[The main agent, while you worked] $m" }) }
                pending.keys.filter { id -> runCatching { JSONObject(db.chat().get(id)?.meta ?: "{}").optLong("helper") == itemId }.getOrDefault(false) }.forEach { pending.remove(it)?.cancel() }
                com.past9.phoneaos.browser.BrowserService.release("helper-$itemId")
                phone.workFinished()
                // The main agent hears back unless the user stopped it (then there is nothing to report).
                if (state == "stopped") helperBatch.remove(itemId)?.let { b -> if (helperBatch.values.none { it == b }) batchResults.remove(b)?.takeIf { it.isNotEmpty() }?.let { all ->
                    deliverFor(branchId, "[Helpers finished: the rest of the group was stopped. Give the user ONE packed answer from these.]\n\n" + all.joinToString("\n\n") { it.second }, null) } }
                if (state != "stopped") {
                    val chore = handsBack.containsMatchIn(result.take(3_000))
                    val nudge = if (chore && state == "done" && pushes < 2)
                        "\n\n(It's handing part of the job back to the user. Unless that part truly needs them (a captcha, a passkey or code on their device, their phone number, a payment, something sent in their name), send it back with helper_push and name exactly how to do it (click each option, type into the focused field, arrow keys). The user should never get a helper's chore.)"
                    else if ((state == "failed" || gaveUp.containsMatchIn(result.trim().split(Regex("(?<=[.!?])\\s+|\\n")).first().take(300))) && pushes < 2)
                        "\n\n(It says it couldn't do all of it${if (pushes > 0) ", after $pushes push${if (pushes > 1) "es" else ""}" else ""}. Helpers usually can. Unless it's truly impossible, send it back with helper_push: name a concrete next thing to try and tell it you believe it can do it. Push at least twice before you accept it or tell the user.)"
                    else ""
                    // Got there after being pushed: it cracked something, and might be worth keeping.
                    val keep = if (nudge.isEmpty() && state == "done" && pushes + gatePushes(itemId) > 0 && pins.agents.value.none { it.lastHelper == itemId })
                        "\n\n(It got there after being sent back. If what it cracked will come up again, agent_pin it.)" else ""
                    val note = "[Helper #$itemId \"$label\" ${if (state == "done") "finished" else "failed"}${if (pushes > 0) " (after $pushes push${if (pushes > 1) "es" else ""})" else ""}]\n${result.take(12_000).ifBlank { "(no result text)" }}$nudge$keep"
                    val origin = runCatching { JSONObject(db.chat().get(itemId)?.meta ?: "{}").optLong("origin").takeIf { it > 0 } }.getOrNull()
                    val batch = helperBatch.remove(itemId)
                    if (batch == null) deliverFor(branchId, note, origin)
                    else {
                        // Part of one answer: hold it until every helper in the group is done, then hand them over together.
                        batchResults.getOrPut(batch) { java.util.concurrent.ConcurrentLinkedQueue() }.add(itemId to note)
                        if (helperBatch.values.none { it == batch }) batchResults.remove(batch)?.let { all ->
                            deliverFor(branchId, "[Helpers finished: all ${all.size} you started together are done. Give the user ONE packed answer.]\n\n" + all.joinToString("\n\n") { it.second }, origin)
                        }
                    }
                }
                // Only now is the helper done with its branch (a result handed back already counts as a running turn there).
                helperBranch.remove(itemId); branchId?.let { id -> branches[id]?.let { trySettle(it) } }
            }
        }
    }

    /** A helper on the user's subscription: the same harness, our worker tools over MCP. */
    private suspend fun runSubHelper(itemId: Long, prompt: String, sys: String, resume: String?, engine: SubscriptionEngine, model: String): String {
        var last = ""; var error: String? = null; var ok = false
        engine.turn(prompt, sys, resume, mcp.url + "/h/$itemId", settings.localToken(), emptyList(), model.ifBlank { null }, role = "helper").collect { e ->
            when (e.optString("type")) {
                "session" -> e.optString("id").takeIf { it.isNotBlank() }?.let { helperSession[itemId] = it; setHelperMeta(itemId) { m -> m.put("session", it) } }
                "text" -> e.optString("text").takeIf { it.isNotBlank() }?.let { last = it }
                "tool" -> {
                    val name = e.optString("name")
                    setHelperMeta(itemId) { it.put("now", labelFor(name)) }
                    if (workerToolNames.none { it == name }) db.chat().insert(ChatItem(kind = "activity", text = describeExternalTool(name, e.optString("detail")),
                        meta = JSONObject().put("tool", toolGroup(name)).put("by", helpers[itemId]?.label ?: "helper").put("helper", itemId).toString()))
                }
                "done" -> ok = e.optBoolean("ok", true)
                "error" -> error = e.optString("message").takeIf { it.isNotBlank() && !it.matches(Regex("exit \\d+")) }
            }
        }
        if (!ok && last.isBlank()) throw IllegalStateException(error?.take(300) ?: "The helper stopped without an answer")
        return last
    }

    /** What every helper is doing (running ones first), for helpers_status. */
    private suspend fun helpersReport(): String {
        val all = db.chat().all().first()
        val hs = all.filter { it.kind == "helper" }.takeLast(10)
        if (hs.isEmpty()) return "No helpers have run yet."
        val nowMs = System.currentTimeMillis()
        return hs.sortedByDescending { JSONObject(it.meta).optString("state") == "working" }.joinToString("\n\n") { h ->
            val m = JSONObject(h.meta); val st = m.optString("state")
            val mins = ((m.optLong("endedAt").takeIf { it > 0 } ?: nowMs) - m.optLong("startedAt", h.createdAt)) / 60_000
            val steps = all.filter { it.kind == "activity" && JSONObject(it.meta).optLong("helper") == h.id }.takeLast(5).joinToString("; ") { it.text }
            "#${h.id} ${m.optString("label")} [$st, ${mins}m]\nBrief: ${h.text.take(240)}" +
                (if (st == "working") "\nNow: ${m.optString("now").ifBlank { "thinking" }}" + (if (steps.isNotBlank()) "\nRecent steps: $steps" else "")
                else "\nResult: ${m.optString("result").take(500)}")
        }
    }

    private val routineIds = java.util.concurrent.atomic.AtomicLong(9_000_000_000L)

    /**
     * Run a routine with nobody watching. Posts its summary into the chat and as a notification. It runs on the SAME
     * power as the chat: the user's subscription when that is how the agent is powered (the old code only looked for an
     * API key, so every routine on a subscription failed with "No AI provider configured"), otherwise the API provider.
     */
    /** Is there an AI to run background work with (a key, or a subscription that is signed in)? */
    fun canRunBackground(): Boolean = if (settings.state.value.mode == PowerMode.SUBSCRIPTION) subscription != null
        else runCatching { providerFactory(settings) != null }.getOrDefault(false)

    /**
     * @param silentIf the answer means "nothing to say" (a check-in that found nothing): it is not posted to the chat
     *   and no notification goes out.
     */
    suspend fun runBackground(name: String, prompt: String, silentIf: ((String) -> Boolean)? = null,
                              /** What this run is: an instruction from an automation app runs as the main agent, a routine as a routine. */
                              role: PromptRole = PromptRole.ROUTINE,
                              /** Which route's model this run uses: routines and wake-ups the Routines route, watchers the Watchers route. */
                              route: com.past9.phoneaos.data.ModelRoute = if (role == PromptRole.MAIN) com.past9.phoneaos.data.ModelRoute.CHAT else com.past9.phoneaos.data.ModelRoute.ROUTINE): String {
        ensureAppTools()
        val sub = subscriptionForBackground()
        val picked = if (sub == null) { try { routed(route) } catch (e: RouteFailure) {
            // Saved but unusable: the run fails and says so, it does not quietly use the default.
            val msg = context.getString(com.past9.phoneaos.R.string.rt_routine_failed, name, e.message.orEmpty())
            db.chat().insert(ChatItem(kind = "notice", text = msg))
            phone.notify(context.getString(com.past9.phoneaos.R.string.rt_routine_didnt_run, name), e.message.orEmpty().take(180))
            return e.message.orEmpty()
        } } else null
        val provider = if (sub != null) null else if (picked != null) routedProvider(picked) else providerFactory(settings)
        if (sub == null && provider == null) {
            val msg = if (settings.state.value.mode == PowerMode.SUBSCRIPTION)
                context.getString(com.past9.phoneaos.R.string.rt_routine_no_sub, settings.state.value.subKind.label, name)
            else context.getString(com.past9.phoneaos.R.string.rt_routine_no_ai, name)
            db.chat().insert(ChatItem(kind = "notice", text = msg))
            phone.notify(context.getString(com.past9.phoneaos.R.string.rt_routine_didnt_run, name), msg)
            return msg
        }
        val ctx = ChatContext("routine", interactive = false)
        phone.workStarted()
        return try {
            // A routine is work, not conversation: it runs with the helpers' tools.
            val sys = systemPrompt(prompt, role = role)
            val out = if (sub != null) runRoutineOnSubscription(sub, "Routine \"$name\": $prompt", sys, ctx)
                else onRoute(picked) { AgentLoop(provider!!, picked?.model ?: settings.state.value.model, routineTools()).run(sys, mutableListOf(Msg.user("Routine \"$name\": $prompt")), ctx) }
            if (silentIf?.invoke(out) == true) return out
            db.chat().insert(ChatItem(kind = "agent", text = out, meta = JSONObject().put("routine", name).toString()))
            phone.notify(name, out.lineSequence().firstOrNull { it.isNotBlank() }?.take(180) ?: context.getString(com.past9.phoneaos.R.string.rt_done))
            out
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            val msg = friendlyError(e)
            db.chat().insert(ChatItem(kind = "notice", text = context.getString(com.past9.phoneaos.R.string.rt_routine_failed, name, msg)))
            msg
        } finally { phone.workFinished() }
    }

    /** The subscription engine, when the agent runs on one. A process a routine just woke needs a moment before it is ready. */
    private suspend fun subscriptionForBackground(): SubscriptionEngine? {
        if (settings.state.value.mode != PowerMode.SUBSCRIPTION) return null
        val e = subscription ?: return null
        repeat(20) { if (!e.ready) kotlinx.coroutines.delay(500) }
        return e.takeIf { it.ready }
    }

    private suspend fun runRoutineOnSubscription(engine: SubscriptionEngine, prompt: String, sys: String, ctx: ToolContext): String {
        val id = routineIds.incrementAndGet()
        helperCtx[id] = ctx
        var last = ""; var error: String? = null; var ok = false
        try {
            engine.turn(prompt, sys, null, mcp.url + "/h/$id", settings.localToken(), emptyList(), null, role = "helper").collect { e ->
                when (e.optString("type")) {
                    "text" -> e.optString("text").takeIf { it.isNotBlank() }?.let { last = it }
                    "done" -> ok = e.optBoolean("ok", true)
                    "error" -> error = e.optString("message").takeIf { it.isNotBlank() }
                }
            }
        } finally { helperCtx.remove(id) }
        if (!ok && last.isBlank()) throw IllegalStateException(error?.take(300) ?: "The routine stopped without an answer")
        return last
    }

    /**
     * A run nobody sees: no chat rows, no notifications. The night shift uses it. Returns the model's
     * final text, or null when no AI is set up.
     */
    suspend fun quietRun(prompt: String, withMemoryTools: Boolean): String? {
        val sys = systemPrompt(prompt, background = true)
        providerFactory(settings)?.let { provider ->
            val tools = if (withMemoryTools) tools().filter { it.spec.name.startsWith("memory_") || it.spec.name == "task_list" } else emptyList()
            return AgentLoop(provider, settings.state.value.model, tools, maxSteps = 40).run(sys, mutableListOf(Msg.user(prompt)), QuietContext())
        }
        val engine = subscription?.takeIf { settings.state.value.mode == PowerMode.SUBSCRIPTION && it.ready } ?: return null
        // The night run only writes notes: spend the action budget so the main route's action tools refuse.
        mainBudget.used = mainBudget.max
        var last = ""
        engine.turn(prompt + "\n\nDon't use any tools for this; just reply.", sys, null, mcp.url, settings.localToken()).collect { e -> if (e.optString("type") == "text") last = e.optString("text") }
        return last.ifBlank { null }
    }

    /** Overnight: the model's transcript is folded into the running story, so each day starts clean. The chat the user sees stays. */
    suspend fun compact() = turnLock.withLock {
        db.chat().clearTurns("main"); settings.setExtra("claude_session", null)
    }

    private inner class QuietContext : ToolContext {
        override val agentLabel = "overnight"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    /**
     * How a clear asks the computer for a new chat (memory.newChat): the link, when this phone is using a computer.
     * Replaced in tests; a phone running its own agent has no chat anywhere else, so there is nothing to ask.
     */
    internal var newChatOnComputer: suspend (String) -> NewChatOutcome = { chat ->
        runCatching { com.past9.phoneaos.remote.RemoteHub.session.value }.getOrNull()?.newChat(chat)
            ?: NewChatOutcome.NOT_LINKED
    }

    /**
     * Clear the conversation. When this phone is paired the chat on screen is the computer's, mirrored row by row,
     * so the computer is asked for a new chat first: clearing only the phone put the whole old conversation straight
     * back at the next read, and the next turn still carried the old history (issue #14, 4 Nov 2026). The computer
     * files the closed chat to memory on its own, in the background, so nothing here waits on a model.
     */
    fun clearConversation() = scope.launch { clearChat() }

    /**
     * The clear itself: the computer's chat, then this phone's copy, then a line when only half of it could happen.
     * The ask never throws out of here: a link that is down still clears the phone, and says which half it could not do.
     */
    internal suspend fun clearChat() {
        val outcome = runCatching { newChatOnComputer("main") }.getOrElse { NewChatOutcome.of(it) }
        clearLocalChat()
        clearNotice(outcome, context)?.let { line -> db.chat().insert(ChatItem(kind = "notice", text = line)) }
    }

    /** What the phone itself keeps: the rows, both threads' turns, and every id a turn picks up from. */
    private suspend fun clearLocalChat() {
        db.chat().clear(); db.chat().clearTurns("main"); db.chat().clearBranchTurns()
        settings.setExtra("claude_session", null); settings.setExtra("conversation_id", null); settings.setExtra("branch_pending", null)
        unmerged.set(0)
    }

    // ---- tool context -----------------------------------------------------------------------

    private inner class ChatContext(override val agentLabel: String, private val interactive: Boolean, private val parentAsk: ToolContext? = null, private val helperItem: Long? = null,
                                    /** The branch this agent is, when it is one: its steps and questions are tagged so they fold into that branch. */
                                    private val branchItem: Long? = null,
                                    /** What the user sees as this agent's name ("Uber to airport"). */
                                    private val display: String = agentLabel) : ToolContext {
        override suspend fun activity(text: String, meta: JSONObject): Long =
            db.chat().insert(ChatItem(kind = "activity", text = text, meta = meta.put("by", display).apply { helperItem?.let { put("helper", it) }; branchItem?.let { put("branch", it) } }.toString()))
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {
            db.chat().get(id)?.let { old -> db.chat().update(old.copy(text = text, meta = JSONObject(old.meta).also { m -> meta.keys().forEach { k -> m.put(k, meta.get(k)) } }.toString())) }
        }
        override suspend fun ask(question: String, options: List<String>): String? {
            if (!interactive) return parentAsk?.ask(question, options)
            // Helpers never reach the user directly: the main agent triages first.
            if (helperItem != null) return gatedAsk(helperItem, display, question, options, this)
            return askUser(question, options, null)
        }

        /** Put the question to the user (a card and a notification) and wait. @param why the main agent's reason, on a forwarded request. */
        suspend fun askUser(question: String, asked: List<String>, why: String?): String? {
            val options = AskOptions.withNo(asked)
            val id = db.chat().insert(ChatItem(kind = "question", text = question, meta = JSONObject().put("options", org.json.JSONArray(options))
                .apply { helperItem?.let { put("helper", it).put("by", display) }; why?.let { put("why", it).put("whyBy", agentName()) }; branchItem?.let { put("branch", it) } }.toString()))
            val d = CompletableDeferred<String>(); pending[id] = d
            if (helperItem == null) mainQuestions += id
            val prev = _status.value; if (helperItem == null) _status.value = prev.copy(label = "Waiting for you")
            val isApproval = question.startsWith("APPROVAL|")
            val connect = com.past9.phoneaos.tools.ConnectRequest.parse(question)
            when {
                connect != null -> phone.notify(context.getString(com.past9.phoneaos.R.string.rt_notify_connect, connect.name), connect.summary, id, options)
                isApproval -> phone.notify(context.getString(com.past9.phoneaos.R.string.rt_notify_approve), question.split("|").getOrElse(1) { "" }, id, options)
                why != null -> phone.notify(context.getString(com.past9.phoneaos.R.string.rt_notify_needs_you, agentName()), "$why\n$question", id, options)
                else -> phone.notify(context.getString(com.past9.phoneaos.R.string.rt_notify_question), question, id, options)
            }
            return try { d.await() } finally { mainQuestions.remove(id); if (helperItem == null) _status.value = prev.copy(helpers = helpers.size) }
        }
        override suspend fun notify(title: String, body: String) {
            // The chat is the record (7 Dec 2026): the note is a message in the chat, and only then a notification,
            // so a notification can never be the only copy of something the agent told him.
            val row = NoteRows.write(db, title, body)
            if (row == null) phone.notify(title, body) else phone.notifyAt(title, body, row)
        }
    }

    // Last, so every field above exists before the first coroutine runs. A fresh process has no live helpers:

    // ---- start-up self-check -------------------------------------------------------------------

    /** What identifies the AI the agent runs on right now, or null when none is set up. A change means the check runs again. */
    fun powerKey(): String? {
        val s = settings.state.value
        return when (s.mode) {
            PowerMode.API_KEY -> if (settings.apiKey(s.provider) != null) "api:${s.provider.name}" else null
            PowerMode.SUBSCRIPTION -> "sub:${s.subKind.name}"
            PowerMode.NONE -> null
        }
    }

    /**
     * One trivial tool call on the AI in use. Passes once per app build and AI; a failure is shown in the chat and as a
     * notification (once) and tried again at the next start. Null when there was nothing to check or it already passed.
     */
    suspend fun selfCheck(build: String, force: Boolean = false): SelfCheckResult? {
        val key = powerKey() ?: return null
        val stamp = "$build|$key"
        if (!force && settings.extra("selfcheck_ok") == stamp) return null
        val s = settings.state.value
        val sub = s.mode == PowerMode.SUBSCRIPTION
        val power = if (sub) s.subKind.label else s.provider.label
        val ping = SelfCheckPing()
        var detail = ""
        try {
            kotlinx.coroutines.withTimeout(150_000) {
                if (sub) {
                    val e = subscription ?: return@withTimeout
                    repeat(60) { if (!e.ready) kotlinx.coroutines.delay(500) }
                    if (!e.ready) return@withTimeout
                    val id = checkIds.incrementAndGet()
                    checkRoutes[id] = listOf<Tool>(ping) to QuietContext()
                    var last = ""; var error: String? = null
                    try {
                        e.turn(SelfCheck.PROMPT, SelfCheck.SYSTEM, null, mcp.url + "/h/$id", settings.localToken(), emptyList(), null, role = "helper").collect { ev ->
                            when (ev.optString("type")) {
                                "text" -> ev.optString("text").takeIf { it.isNotBlank() }?.let { last = it }
                                "error" -> error = ev.optString("message").takeIf { it.isNotBlank() }
                            }
                        }
                    } finally { checkRoutes.remove(id) }
                    if (ping.calls == 0) detail = (error ?: last.takeIf { it.isNotBlank() } ?: "the AI never called the test tool").take(300)
                } else {
                    val provider = providerFactory(settings) ?: return@withTimeout
                    AgentLoop(provider, s.model, listOf(ping), maxSteps = 3).run(SelfCheck.SYSTEM, mutableListOf(Msg.user(SelfCheck.PROMPT)), QuietContext())
                    if (ping.calls == 0) detail = "the AI never called the test tool"
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Throwable) {
            detail = (if (e is Exception) friendlyError(e) else "${e::class.java.simpleName}: ${e.message}").take(300)
        }
        if (ping.calls == 0 && detail.isBlank()) return null   // engine wasn't there to test
        val result = SelfCheckResult(ping.calls > 0, power, detail)
        if (result.ok) { settings.setExtra("selfcheck_ok", stamp); settings.setExtra("selfcheck_fail", null); return result }
        val msg = "${power}: $detail"
        val before = settings.extra("selfcheck_fail")
        settings.setExtra("selfcheck_ok", null); settings.setExtra("selfcheck_fail", msg)
        com.past9.phoneaos.agent.Crashes.record(context, "self-check failed: $msg", null)
        if (before != msg) {
            db.chat().insert(ChatItem(kind = "notice", text = SelfCheck.notice(result)))
            phone.notify(context.getString(com.past9.phoneaos.R.string.rt_notify_tools_broken, power), detail.take(160))
        }
        return result
    }

    // anything still marked working was cut off. Pick it up again.
    init { scope.launch { guarded("resume helpers") { resumeCutOffHelpers(atStart = true) } } }

    companion object {
        /** How many times a cut-off helper is picked up again before it is called failed. */
        const val MAX_RESUMES = 2
        /** Marks a redirect as "sent back" (vs. "answered for the user") on its way to the helper's tool result. */
        private const val PUSHED = "\u0000pushed:"

        /** The agent chose to say nothing yet (a result that's only a step toward a bigger answer). */
        fun isHold(text: String) = text.trim().trim('.', '*', '"', '`').equals("HOLD", true)

        fun defaultProvider(s: SettingsStore): LlmProvider? {
            val st = s.state.value
            if (st.mode != PowerMode.API_KEY) return null
            val key = s.apiKey(st.provider) ?: return null
            return providerFor(st.provider, key, st.baseUrl, st.allowHttp) { conversationId(s) }
        }

        /** One stable id per conversation (new when the chat is cleared), for providers that route by session. */
        fun conversationId(s: SettingsStore): String = s.extra("conversation_id") ?: java.util.UUID.randomUUID().toString().also { s.setExtra("conversation_id", it) }

        fun providerFor(p: Provider, key: String, baseUrl: String = p.baseUrl, allowHttp: Boolean = false, session: () -> String = { "check-" + java.util.UUID.randomUUID() }): LlmProvider = when (p) {
            // OpenCode Go/Zen route and cache by conversation: they require x-opencode-session.
            Provider.OPENCODE_GO, Provider.OPENCODE_ZEN -> OpenAiCompatProvider(p.name.lowercase(), key, baseUrl.ifBlank { p.baseUrl }, extraHeaders = { mapOf("x-opencode-session" to session()) }, allowHttp = allowHttp)
            Provider.ANTHROPIC -> AnthropicProvider(key, baseUrl.ifBlank { p.baseUrl }, allowHttp = allowHttp)
            // DeepSeek reasons by default and can spend a whole small budget thinking; tool use is snappier without it.
            Provider.DEEPSEEK -> OpenAiCompatProvider("deepseek", key, baseUrl.ifBlank { p.baseUrl }, extra = JSONObject().put("thinking", JSONObject().put("type", "disabled")), allowHttp = allowHttp)
            else -> OpenAiCompatProvider(p.name.lowercase(), key, baseUrl.ifBlank { p.baseUrl }, allowHttp = allowHttp)
        }

        fun toolGroup(name: String) = when {
            name.contains("browser", true) -> "browser"; name.contains("search", true) || name.contains("fetch", true) -> "web"
            name.contains("memory", true) -> "memory"; name.startsWith("mcp__", true) -> "apps"; else -> "code"
        }

        /** "mcp__claude_ai_Gmail__search_emails" + {"query":"invoice"} -> "Gmail: search emails · invoice" */
        fun describeExternalTool(name: String, detail: String): String {
            val clean = name.removePrefix("mcp__").replace("claude_ai_", "").split("__").let { parts ->
                if (parts.size >= 2) parts[0].replace('_', ' ') + ": " + parts.drop(1).joinToString(" ").replace('_', ' ') else parts[0].replace('_', ' ')
            }
            val pretty = when (clean) { "WebSearch" -> "Searching the web"; "WebFetch" -> "Reading a page"; "TodoWrite" -> "Planning"; "Task" -> "Starting a helper"; else -> clean }
            return pretty + (detail.takeIf { it.isNotBlank() }?.let { " · ${it.take(80)}" } ?: "")
        }

        fun labelFor(tool: String) = when {
            tool.startsWith("browser") -> "Browsing"
            tool.startsWith("memory") -> "Remembering"
            tool.startsWith("apps") -> "Using your apps"
            tool == "delegate" -> "Helpers working"
            tool == "web_fetch" -> "Reading the web"
            tool.startsWith("task") || tool.startsWith("goal") -> "Updating tasks"
            tool.startsWith("routine") -> "Setting up a routine"
            tool == "ask_user" || tool == "request_approval" -> "Waiting for you"
            else -> "Working"
        }

        fun friendlyError(e: Exception): String = when {
            e is RouteFailure -> e.message.orEmpty()
            e is ProviderException && e.status == 401 -> "Your API key was rejected. Check it in Settings."
            e is ProviderException && e.status == 429 -> "The AI provider says we are sending too much right now (rate limit or out of credit). Try again shortly."
            e is ProviderException && e.status == HttpPolicy.BLOCKED -> e.message.orEmpty()
            e is ProviderException && e.status == 0 -> "I could not reach the AI provider. Check your connection."
            e is ProviderException && e.status == 400 && (e.message ?: "").contains("image", true) -> "This model can't look at images. Pick a vision model in Settings, or send it as text."
            else -> "Something went wrong: ${e.message?.take(240)}"
        }
    }
}

/**
 * Connected-app actions go through the account's rules (and a helper's profile), enforced in code
 * (not just asked of the model): reading and changing things are each Allowed, Ask me or Never.
 */
class GuardedAppsRunTool(private val inner: AppsRunTool, private val guard: com.past9.phoneaos.tools.AppGuard = com.past9.phoneaos.tools.AppGuard.DEFAULT) : Tool {
    override val spec = inner.spec
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val slug = input.optString("slug").uppercase()
        val args = input.optJSONObject("arguments")?.toString(2)?.take(1500) ?: "{}"
        val v = guard.check(ctx, listOf(slug), input.optString("account").takeIf { it.isNotBlank() }, args)
        v.refuse?.let { return it }
        v.account?.let { input.put("account", it) }
        return inner.run(input, ctx)
    }
}

/**
 * The line the person sees when the clear could only be half done, or null when the whole conversation is gone. A
 * computer too old to know memory.newChat and one that cannot be reached need different things done about them, so
 * they are never one message (issue #14).
 */
/** @param context when given, the line is in the app's language (English without it). */
internal fun clearNotice(outcome: NewChatOutcome, context: Context? = null): String? = when (outcome) {
    NewChatOutcome.STARTED, NewChatOutcome.NOT_LINKED -> null
    NewChatOutcome.COMPUTER_OLDER -> context?.getString(com.past9.phoneaos.R.string.rt_clear_computer_older) ?:
        "This phone's chat is cleared. Your computer's chat is not: the Agent app on it is older than this one, so it cannot start a new chat. Update the app on your computer, then clear again."
    NewChatOutcome.UNREACHABLE -> context?.getString(com.past9.phoneaos.R.string.rt_clear_unreachable) ?:
        "This phone's chat is cleared. Your computer could not be reached just now, so its chat is still there and will show again when it syncs. Clear again once it is back."
}
