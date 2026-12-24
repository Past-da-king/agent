package com.past9.phoneaos.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

data class PageState(val url: String = "", val title: String = "", val loading: Boolean = false)

/**
 * The agent's browser: ONE WebView that lives as long as the BrowserService, laid out offscreen
 * at phone size so pages load, run JavaScript and can be screenshotted while the user is in
 * another app. When the user opens the Browser screen the same WebView is attached to it, so
 * they can watch, or take over for a sign-in or captcha, and hand it back.
 */
class BrowserEngine(private val context: Context, val profile: String = "Personal") {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var pageDone: CompletableDeferred<Unit>? = null
    private val _page = MutableStateFlow(PageState())
    val page: StateFlow<PageState> = _page

    private val width = 1080
    private val height = 2340

    /** The main page plus any popups it opened (OAuth "Sign in with Google" windows). The top one is live. */
    private val stack = ArrayList<WebView>()
    private var container: ViewGroup? = null
    @Volatile var lastUsed = System.currentTimeMillis(); private set
    /** Something the agent should know about the page that the page itself won't say (a blocked sign-in, a download). */
    @Volatile var notice: String? = null
    /** How the last main-page load ended, for [SiteHealth]: the HTTP status the site answered with, or the browser's load error. */
    @Volatile var lastStatus: Int? = null; private set
    @Volatile var lastError: String? = null; private set
    /** Counts page loads that have started, so a caller can tell the page it asked for from the one that was already finishing. */
    @Volatile var navSeq = 0; private set
    /** Files the agent wants to hand to the next file picker a page opens (browser_upload). */
    @Volatile var pendingUpload: List<android.net.Uri>? = null
    @Volatile var uploadsServed = 0
    val attached: Boolean get() = container != null
    /** What the page said on its console, newest last (for browser_console). */
    val consoleLog = java.util.concurrent.ConcurrentLinkedDeque<String>()
    /** Requests the browser itself made while network logging is on: all of them, with headers (for browser_network). */
    class NativeReq(val at: Long, val method: String, val url: String, val headers: String)
    val nativeLog = java.util.concurrent.ConcurrentLinkedDeque<NativeReq>()
    @Volatile var netOn = false
    private var phoneUa: String? = null
    @Volatile var desktop = false; private set
    fun touch() { lastUsed = System.currentTimeMillis() }

    @SuppressLint("SetJavaScriptEnabled")
    fun create() = main.post {
        if (web != null) return@post
        web = newWebView().also { stack += it; layoutOffscreen(it); it.loadUrl("about:blank") }
    }

    /** Every window, main or popup, gets the same profile, settings and handlers. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(): WebView = WebView(context.applicationContext).apply {
        // Each profile is its own cookie jar: work and personal accounts stay signed in side by side.
        // WebView hides SharedArrayBuffer unless the app names the site. WhatsApp Web's calling needs it (threaded
        // WebAssembly), and so do editors and models that run in the page. The list is the user's own (Settings >
        // Browser), exact https sites only, never "*": naming a site relaxes a Spectre guard for that site.
        val isolated = runCatching { com.past9.phoneaos.App.graph(context).settings.isolatedOrigins() }.getOrDefault(IsolatedOrigins.DEFAULT)
        val canIsolate = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.CROSS_ORIGIN_ISOLATED_ALLOWLIST)
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) runCatching {
            val p = androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(profile)
            // An older WebView has no such list: nothing happens, and sites that need it say so themselves.
            IsolatedOrigins.apply(canIsolate, isolated) { p.setCrossOriginIsolatedAllowlist(it) }
            androidx.webkit.WebViewCompat.setProfile(this, profile)
        }
        // No separate profiles on this WebView: everything runs in the default one, so the list goes there.
        else if (canIsolate) runCatching {
            androidx.webkit.ProfileStore.getInstance().getProfile(androidx.webkit.Profile.DEFAULT_PROFILE_NAME)
                ?.let { p -> IsolatedOrigins.apply(true, isolated) { p.setCrossOriginIsolatedAllowlist(it) } }
        }
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        // Sign-in popups (window.open + opener.postMessage) need real windows to open into.
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setGeolocationEnabled(true)
        // Look like Chrome, not an embedded WebView: Google refuses sign-in to "; wv" user agents.
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+(\\.\\d+)* "), "")
        if (phoneUa == null) phoneUa = settings.userAgentString
        val xrw = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)
        if (xrw) runCatching { androidx.webkit.WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet()) }
            .onFailure { android.util.Log.w("AgentBrowser", "X-Requested-With allow-list failed", it) }
        // The UA string alone leaves the client hints saying "Android WebView" (Sec-CH-UA), which
        // Google reads too: present the same Chrome brands Chrome itself sends.
        val uam = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)
        if (uam) runCatching {
            val cur = androidx.webkit.WebSettingsCompat.getUserAgentMetadata(settings)
            val full = Regex("Chrome/([\\d.]+)").find(settings.userAgentString)?.groupValues?.get(1) ?: cur.fullVersion ?: "143.0.0.0"
            val major = full.substringBefore('.')
            fun brand(b: String, v: String, f: String) = androidx.webkit.UserAgentMetadata.BrandVersion.Builder().setBrand(b).setMajorVersion(v).setFullVersion(f).build()
            androidx.webkit.WebSettingsCompat.setUserAgentMetadata(settings, androidx.webkit.UserAgentMetadata.Builder(cur)
                .setBrandVersionList(listOf(brand("Google Chrome", major, full), brand("Chromium", major, full), brand("Not.A/Brand", "99", "99.0.0.0")))
                .setFullVersion(full).setMobile(true).setPlatform("Android").build())
        }.onFailure { android.util.Log.w("AgentBrowser", "UA metadata failed", it) }
        android.util.Log.i("AgentBrowser", "X-Requested-With removable=$xrw, UA metadata=$uam, UA=${settings.userAgentString}")
        // No WebAuthn: browser-mode passkeys need CREDENTIAL_MANAGER_SET_ORIGIN, which only privileged
        // apps hold. With it on, any site asking for a passkey (Microsoft sign-in) threw a SecurityException
        // on the main thread and killed the app. Left off, sites fall back to password or code sign-in.
        val cookies = if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE))
            runCatching { androidx.webkit.WebViewCompat.getProfile(this).cookieManager }.getOrNull() ?: CookieManager.getInstance() else CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(this, true)
        webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                consoleLog.add("${m.messageLevel().name.lowercase()}: ${m.message().take(400)}  (${m.sourceId().substringAfterLast('/').take(60)}:${m.lineNumber()})")
                while (consoleLog.size > 200) consoleLog.pollFirst()
                return true
            }
            // Sites that ask for the location (store finders, delivery) get the phone's, once the app has it.
            // Held: yes at once. Not held: Android asks him once (a notification opens the app when it is in the background)
            // and the page always gets an answer; before 0.15.3 it waited three minutes with nothing on screen.
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
                if (com.past9.phoneaos.system.PermissionBroker.granted(context, com.past9.phoneaos.tools.PhoneLocation.FOREGROUND)) { callback.invoke(origin, true, false); return }
                com.past9.phoneaos.App.graph(context).scope.launch {
                    val ok = com.past9.phoneaos.tools.PhoneLocation.webAllowed(context, origin)
                    main.post { callback.invoke(origin, ok, false) }
                }
            }
            // Camera, microphone and protected media for pages: granted when the app itself holds the Android permission.
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                val grant = com.past9.phoneaos.tools.PhoneLocation.webResources(request.resources) {
                    androidx.core.content.ContextCompat.checkSelfPermission(context, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                main.post { if (grant.isEmpty()) request.deny() else request.grant(grant) }
            }
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                val child = newWebView()
                push(child)
                (resultMsg.obj as WebView.WebViewTransport).webView = child
                resultMsg.sendToTarget()
                return true
            }
            override fun onCloseWindow(window: WebView) { pop(window) }
            // <input type=file>: the phone's own picker, so uploads work like in Chrome.
            override fun onShowFileChooser(view: WebView, callback: android.webkit.ValueCallback<Array<android.net.Uri>>, params: FileChooserParams): Boolean {
                pendingUpload?.let { files -> pendingUpload = null; uploadsServed++; callback.onReceiveValue(files.toTypedArray()); return true }
                val types = params.acceptTypes.orEmpty().map { it.trim() }.filter { it.isNotEmpty() && it.contains('/') }.ifEmpty { listOf("*/*") }.toTypedArray()
                com.past9.phoneaos.App.graph(context).scope.launch {
                    val r = com.past9.phoneaos.tools.FilePickBroker.Request(types)
                    com.past9.phoneaos.tools.FilePickBroker.pending.value = r
                    val uris = kotlinx.coroutines.withTimeoutOrNull(300_000) { r.result.await() }
                    main.post { callback.onReceiveValue(uris?.takeIf { it.isNotEmpty() }?.toTypedArray()) }
                }
                return true
            }
        }
        // Downloads land in the phone's Downloads folder, with this profile's cookies so signed-in files work.
        setDownloadListener { url, userAgent, disposition, mime, _ ->
            if (!url.startsWith("http")) return@setDownloadListener
            runCatching {
                val name = android.webkit.URLUtil.guessFileName(url, disposition, mime)
                val req = android.app.DownloadManager.Request(android.net.Uri.parse(url))
                    .addRequestHeader("Cookie", cookies.getCookie(url) ?: "").addRequestHeader("User-Agent", userAgent)
                    .setMimeType(mime).setTitle(name)
                    .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name)
                context.getSystemService(android.app.DownloadManager::class.java).enqueue(req)
                notice = "Downloading $name to the phone's Downloads folder."
            }
        }
        // Web notifications: WebView has none, so give pages one that hands them to the app.
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val notifications = WebNotifications(context)
            androidx.webkit.WebViewCompat.addWebMessageListener(this, "__aosWeb", setOf("*")) { _, message, origin, mainFrame, _ ->
                if (message.type == androidx.webkit.WebMessageCompat.TYPE_STRING) {
                    notifications.receive(origin, mainFrame, message.data.orEmpty())
                }
            }
        }
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
            runCatching { androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, WebNotifications.SHIM, setOf("*")); androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, com.past9.phoneaos.connections.PageJs.NET_SHIM, setOf("*")) }
        // The agent's voice in a WhatsApp Web call: only when the user switched it on, only on that site, and the hooks
        // pass sound through until a call voice is started (browser_call_voice, place_whatsapp_call).
        if (runCatching { com.past9.phoneaos.App.graph(context).settings.callBridgeOn() }.getOrDefault(false)) installCallBridge(this)
        webViewClient = object : WebViewClient() {
            // Links into other apps (intent://, market://, mailto:) used to load as a blank error page.
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
                val url = request.url.toString()
                val scheme = request.url.scheme?.lowercase() ?: return false
                if (scheme in setOf("http", "https", "about", "data", "blob", "javascript", "file")) return false
                if (scheme == "intent") {
                    val intent = runCatching { android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return true
                    intent.getStringExtra("browser_fallback_url")?.takeIf { it.startsWith("http") }?.let { view.loadUrl(it); return true }
                    if (attached) runCatching {
                        intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE); intent.component = null; intent.selector = null
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(intent)
                    }
                    else notice = "This link wants to open another app (${intent.`package` ?: "an app"}). Skip it or ask the user."
                    return true
                }
                if (attached) runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, request.url).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else notice = "This link opens another app ($scheme:). Skip it or ask the user."
                return true
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (view === web) { _page.value = PageState(url, view.title ?: "", true); notice = null; lastStatus = null; lastError = null; navSeq++ }
                if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) { view.evaluateJavascript(WebNotifications.SHIM, null); view.evaluateJavascript(com.past9.phoneaos.connections.PageJs.NET_SHIM, null) }
            }
            // While network logging is on, note every request the browser makes (pages, scripts, workers, frames), with its headers.
            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                if (netOn) noteRequest(request)
                return null
            }
            override fun onReceivedHttpError(view: WebView, request: android.webkit.WebResourceRequest, errorResponse: android.webkit.WebResourceResponse) {
                if (view === web && request.isForMainFrame) lastStatus = errorResponse.statusCode
            }
            override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                if (view === web && request.isForMainFrame) lastError = "${error.description} (${error.errorCode})"
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (view === web) { _page.value = PageState(url, view.title ?: "", false); pageDone?.complete(Unit) }
                // Google says so in words when it refuses a sign-in here; surface it instead of a dead end.
                if (url.contains("accounts.google.com")) view.evaluateJavascript("(document.body&&document.body.innerText||'').slice(0,4000)") { t ->
                    if (t != null && Regex("disallowed_useragent|may not be secure|Couldn.t sign you in|isn.t secure", RegexOption.IGNORE_CASE).containsMatchIn(t))
                        notice = "Google refused this sign-in inside this browser. Use the site's email or password option instead, or hand the browser to the user (browser_handoff) to try."
                }
            }
        }
    }

    /** The agent's voice in a WhatsApp Web call. Null unless the user switched it on before this browser opened and the WebView can carry it. */
    @Volatile var callBridge: CallBridge? = null; private set
    /** The WhatsApp Web page that last said hello: messages for the page go here. */
    @Volatile private var callReply: androidx.webkit.JavaScriptReplyProxy? = null

    /** The page script each window carries while the switch is on, kept so it can be taken out again. */
    private val callScripts = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
    private fun canBridge() = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER) &&
        androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)

    /** Main thread. Gives one window the listener and the page script, once. They take effect on its next page load. */
    private fun installCallBridge(w: WebView) {
        if (!canBridge() || callScripts.containsKey(w)) return
        runCatching {
            val bridge = callBridge ?: newCallBridge().also { callBridge = it }
            androidx.webkit.WebViewCompat.addWebMessageListener(w, CallBridgeProtocol.OBJECT, setOf(CallBridgeProtocol.ORIGIN)) { _, message, origin, isMainFrame, reply ->
                if (!isMainFrame || origin.toString().trimEnd('/') != CallBridgeProtocol.ORIGIN) return@addWebMessageListener
                callReply = reply
                // The switch may have been turned off and on again since this window got its listener: speak to the bridge of now.
                (callBridge ?: bridge).onPageMessage(message.data)
            }
            callScripts[w] = androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, CallBridgeJs.HOOKS, setOf(CallBridgeProtocol.ORIGIN))
        }.onFailure { android.util.Log.w("AgentBrowser", "call bridge not installed", it) }
    }

    /**
     * The switch changed in Settings (or a tool found it on in a browser that opened before it was): this browser
     * takes it now. Before 0.15.34 the switch was only read when a browser opened, so after turning it on the
     * browser had to sit idle until its service closed it (minutes) and be opened again. A WhatsApp Web page that is
     * open is loaded again, because the page script only goes into a page as it loads.
     */
    fun applyCallBridge(on: Boolean) = main.post {
        if (on) {
            if (!canBridge()) return@post
            val fresh = stack.any { !callScripts.containsKey(it) }
            stack.forEach(::installCallBridge)
            if (fresh) web?.let { w -> if ((w.url ?: "").startsWith(CallBridgeProtocol.ORIGIN)) w.reload() }
        } else {
            if (callScripts.isEmpty() && callBridge == null) return@post
            runCatching { callBridge?.stop() }
            stack.forEach { w ->
                callScripts.remove(w)?.let { runCatching { it.remove() } }
                runCatching { androidx.webkit.WebViewCompat.removeWebMessageListener(w, CallBridgeProtocol.OBJECT) }
            }
            callBridge = null; callReply = null
            web?.let { w -> if ((w.url ?: "").startsWith(CallBridgeProtocol.ORIGIN)) w.reload() }
        }
    }

    /** The call bridge, put in now when the switch is on and this browser opened before it was. Null when the switch is off or the WebView can't carry it. */
    suspend fun ensureCallBridge(): CallBridge? {
        callBridge?.let { return it }
        if (!runCatching { com.past9.phoneaos.App.graph(context).settings.callBridgeOn() }.getOrDefault(false)) return null
        onMain<Unit> { _, cb -> stack.forEach(::installCallBridge); cb(Unit) }
        return callBridge
    }

    /** A WhatsApp call the agent placed with place_whatsapp_call that is still going, and how the last one went. */
    @Volatile var callRun: kotlinx.coroutines.Deferred<WhatsAppCall.Result>? = null
    @Volatile var callNow: WhatsAppCall? = null
    @Volatile var lastCall: JSONObject? = null

    /** The open page as [WhatsAppCall] sees it: its scripts run in the page, and every look keeps the browser from closing for being idle. */
    fun callPage(): WhatsAppCall.Page = object : WhatsAppCall.Page {
        private suspend fun run(js: String, args: JSONObject = JSONObject(), timeoutMs: Long = 15_000): JSONObject? { touch(); return WhatsAppCall.value(runAsync(js, args, timeoutMs)) }
        override suspend fun info() = WhatsAppCall.parseInfo(run(WhatsAppCallJs.INFO))
        override suspend fun open() { goto(CallBridgeProtocol.ORIGIN + "/") }
        override suspend fun enableCalling(number: String) = run(WhatsAppCallJs.ENABLE_CALLING, JSONObject().put("number", number)).let { WhatsAppCall.Chat(it?.optBoolean("ok") == true, why = it?.optString("why") ?: "The page did not answer.") }
        override suspend fun openChat(chat: String, reopen: Boolean) = WhatsAppCall.parseChat(run(WhatsAppCallJs.OPEN_CHAT, JSONObject().put("chat", chat).put("reopen", reopen), 20_000))
        override suspend fun hasCallButton() = run(WhatsAppCallJs.HAS_BUTTON)?.let { it.optBoolean("button") && !it.optBoolean("disabled") } ?: false
        override suspend fun pressCall() = run(WhatsAppCallJs.PRESS_CALL)?.optBoolean("ok") ?: false
        override suspend fun state() = WhatsAppCall.parseState(run(WhatsAppCallJs.STATE, timeoutMs = 8_000))
        override suspend fun hangUp() = run(WhatsAppCallJs.HANG_UP)?.optBoolean("ok") ?: false
        override suspend fun leave() { goto("about:blank") }
    }

    /** The call voice as [WhatsAppCall] sees it. */
    fun callVoice(bridge: CallBridge?): WhatsAppCall.Voice = object : WhatsAppCall.Voice {
        override val on get() = bridge != null
        override suspend fun start(peer: String, goal: String, minSeconds: Int): String? { val b = bridge ?: return "The call voice is off."; val said = b.start(peer, goal, minSeconds); return if (b.running) null else said }
        override fun answered() { bridge?.answered() }
        override val endRequested get() = bridge?.endRequested ?: false
        override val failed get() = bridge?.failed
        override val turns get() = bridge?.turns ?: 0
        override fun nudge(text: String) { bridge?.nudge(text) }
        override fun words() = bridge?.words().orEmpty()
        override fun stop() { bridge?.stop() }
        override fun ended(by: String, why: String, whatsapp: JSONObject?) { bridge?.callEnded(by, why, whatsapp) }
        override fun diagnostics() = bridge?.diagnostics()
    }

    /** Longer than the longest call the agent may place, ringing included. */
    private val CALL_HOLD_MS = 45 * 60_000L
    private var callWake: android.os.PowerManager.WakeLock? = null
    private var callWifi: android.net.wifi.WifiManager.WifiLock? = null

    /**
     * While the agent speaks in a call, the phone stays awake and on Wi-Fi with the screen off: a call that goes on
     * in a pocket must not be put to sleep. Let go the moment the voice stops, and by itself after [CALL_HOLD_MS].
     */
    private fun holdForCall(on: Boolean) = synchronized(this) {
        runCatching {
            if (on) {
                val wake = callWake ?: (context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "agent:whatsapp-call").apply { setReferenceCounted(false) }.also { callWake = it }
                wake.acquire(CALL_HOLD_MS)
                @Suppress("DEPRECATION")
                val wifi = callWifi ?: (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                    .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "agent:whatsapp-call").apply { setReferenceCounted(false) }.also { callWifi = it }
                wifi.acquire()
            } else {
                callWake?.takeIf { it.isHeld }?.release()
                callWifi?.takeIf { it.isHeld }?.release()
            }
        }
        Unit
    }

    /** The real wiring of [CallBridge]: the voice as phone calls get it (the computer's one-use token, or this phone's key), the words saved as a call. */
    private fun newCallBridge(): CallBridge {
        val g = com.past9.phoneaos.App.graph(context)
        val auth: suspend () -> com.past9.phoneaos.voice.LiveAuth.Token = auth@{
            val key = g.settings.voiceKey("gemini")
            val r = com.past9.phoneaos.remote.RemoteHub.session.value
            if (r != null) {
                val t = try { com.past9.phoneaos.voice.LiveAuth.parse(r.call("voice.liveToken", emptyList(), 20_000)) }
                    catch (e: Exception) { com.past9.phoneaos.voice.LiveAuth.Token.No(if (com.past9.phoneaos.voice.LiveAuth.isOldComputer(e.message)) com.past9.phoneaos.voice.LiveAuth.OLD_COMPUTER else e.message ?: "Your computer didn't answer the call request.", false) }
                if (t is com.past9.phoneaos.voice.LiveAuth.Token.Ok || key == null) return@auth t
            }
            if (key != null) com.past9.phoneaos.voice.LiveAuth.Token.Ok(com.past9.phoneaos.voice.LiveAuth.keyUrl(key), "", "")
            else com.past9.phoneaos.voice.LiveAuth.Token.No(com.past9.phoneaos.voice.CallController.reason(false, false).orEmpty(), true)
        }
        return CallBridge(
            toPage = { msg -> val r = callReply; if (r == null) false else { main.post { runCatching { r.postMessage(msg) } }; true } },
            auth = auth,
            open = { url, model, voice, system, tools, onEvent ->
                val s = g.settings.state.value
                com.past9.phoneaos.voice.LiveSession(url, model, s.ttsVoice.takeIf { s.ttsProvider == "gemini" && it.isNotBlank() } ?: voice, system, tools = tools,
                    renew = { (kotlinx.coroutines.runBlocking { runCatching { auth() }.getOrNull() } as? com.past9.phoneaos.voice.LiveAuth.Token.Ok)?.url }, onEvent = onEvent)
            },
            save = { began, ended, lines ->
                val r = com.past9.phoneaos.remote.RemoteHub.session.value
                // Linked: one call row in the computer's chat, like a call held there. Alone: the agent remembers what was said.
                if (r != null) g.scope.launch { runCatching { r.call("voice.callSave", listOf(com.past9.phoneaos.voice.LiveAuth.record(began, ended, lines)), 30_000) } }
                else g.runtime.rememberCall(CallBridge.transcript(lines))
            },
            names = { g.settings.state.value.let { (it.agentName.takeIf { n -> n != "Your agent" } ?: "") to it.userName } },
            keepAlive = ::touch,
            hold = ::holdForCall,
        )
    }

    /** The list changed in Settings: hand it to this browser's profile now. Pages pick it up when they next load. */
    fun applyIsolation(origins: List<String>) = main.post {
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.CROSS_ORIGIN_ISOLATED_ALLOWLIST)) return@post
        runCatching {
            val name = if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) profile else androidx.webkit.Profile.DEFAULT_PROFILE_NAME
            androidx.webkit.ProfileStore.getInstance().getProfile(name)?.let { p -> IsolatedOrigins.apply(true, origins) { p.setCrossOriginIsolatedAllowlist(it) } }
        }
    }

    private val staticExt = Regex("\\.(png|jpe?g|gif|webp|svg|ico|css|woff2?|ttf|otf|mp4|webm|mp3|m4a|avif|map)(\\?|$)", RegexOption.IGNORE_CASE)
    private val secretHeader = Regex("authorization|cookie|csrf|xsrf|token|api[-_]?key|secret|session|signature", RegexOption.IGNORE_CASE)

    private fun noteRequest(r: android.webkit.WebResourceRequest) {
        val url = r.url.toString()
        val accept = r.requestHeaders["Accept"].orEmpty()
        if (staticExt.containsMatchIn(url) || accept.startsWith("image/") || accept.startsWith("text/css") || url.startsWith("data:") || url.startsWith("blob:")) return
        // Header names always; values only for harmless ones, short. Anything that could carry a login is shown as [set].
        val headers = r.requestHeaders.entries.joinToString("; ") { (k, v) -> if (secretHeader.containsMatchIn(k)) "$k=[set]" else if (k.equals("User-Agent", true) || k.equals("Accept-Language", true) || k.equals("Accept-Encoding", true)) k else "$k=${v.take(60)}" }
        nativeLog.add(NativeReq(System.currentTimeMillis(), r.method, url.take(300), headers.take(500)))
        while (nativeLog.size > 300) nativeLog.pollFirst()
    }

    /** Run script text in the page as the app itself (no site security policy applies); returns what it evaluates to, as JSON. */
    suspend fun evalRaw(script: String): String = onMain<String> { w, cb -> w.evaluateJavascript(script) { cb(it ?: "null") } } ?: "timeout"

    /** Evaluate [body] (an async function body that sees `args`) in the page and wait for what it returns, as JSON {ok,v} or {ok:false,e}. */
    suspend fun runAsync(body: String, args: JSONObject, timeoutMs: Long = 30_000): String {
        val P = com.past9.phoneaos.connections.PageJs
        val slot = "__aosR" + System.nanoTime()
        when (P.text(js(P.start(slot, body, args)))) {
            "timeout" -> return """{"ok":false,"e":"The page didn't respond"}"""
            "blocked" -> {
                // This site forbids building a function from text. Inject the body as script text instead.
                js(P.pending(slot)); evalRaw(P.direct(slot, body, args)); kotlinx.coroutines.delay(250)
                if (js(P.startedState(slot)) == "0") { js(P.clear(slot)); return """{"ok":false,"e":"Syntax: the body doesn't parse (${body.length} characters)"}""" }
            }
        }
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val r = js(com.past9.phoneaos.connections.PageJs.poll(slot))
            if (r != "null" && r != "timeout") { js(com.past9.phoneaos.connections.PageJs.clear(slot)); return r }
            kotlinx.coroutines.delay(200)
        }
        js(com.past9.phoneaos.connections.PageJs.clear(slot))
        return """{"ok":false,"e":"Timed out after ${timeoutMs / 1000}s"}"""
    }

    /** "" when [body] parses as an async function body, else the error. */
    suspend fun syntaxError(body: String): String = com.past9.phoneaos.connections.PageJs.text(js(com.past9.phoneaos.connections.PageJs.syntax(body))).let { if (it == "timeout") "" else it }

    /** Start or stop recording what the site sends (the page's fetch/XHR/WebSocket calls and the browser's own requests). */
    suspend fun netControl(on: Boolean) {
        netOn = on
        if (on) { nativeLog.clear(); js(com.past9.phoneaos.connections.PageJs.netClear()) }
        js(if (on) com.past9.phoneaos.connections.PageJs.netStart() else com.past9.phoneaos.connections.PageJs.netStop())
    }

    /** Switch between a phone browser and a desktop one (WhatsApp Web, and others, refuse a phone). Reload the page after. */
    suspend fun setDesktop(on: Boolean) {
        desktop = on
        onMain<Unit> { w, cb ->
            val st = w.settings
            val full = Regex("Chrome/([\\d.]+)").find(st.userAgentString)?.groupValues?.get(1) ?: "143.0.0.0"
            st.userAgentString = if (on) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$full Safari/537.36" else (phoneUa ?: st.userAgentString)
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) runCatching {
                androidx.webkit.WebSettingsCompat.setUserAgentMetadata(st, androidx.webkit.UserAgentMetadata.Builder(androidx.webkit.WebSettingsCompat.getUserAgentMetadata(st))
                    .setMobile(!on).setPlatform(if (on) "Linux" else "Android").build())
            }
            st.useWideViewPort = true; st.loadWithOverviewMode = true
            cb(Unit)
        }
    }

    /** A popup opened: it becomes the live window (for the user watching and for the agent's tools). */
    private fun push(child: WebView) {
        val prev = stack.lastOrNull()
        stack += child; web = child
        container?.let { c -> prev?.let { c.removeView(it) }; c.addView(child, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) } ?: layoutOffscreen(child)
        _page.value = PageState(child.url ?: "", child.title ?: "", true)
    }

    /** The popup closed itself (sign-in done): back to the page that opened it. */
    private fun pop(window: WebView) {
        if (stack.size <= 1 || !stack.remove(window)) return
        container?.removeView(window)
        window.destroy()
        val top = stack.last(); web = top
        container?.let { c -> if (top.parent == null) c.addView(top, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        _page.value = PageState(top.url ?: "", top.title ?: "", false)
    }

    private fun layoutOffscreen(v: WebView) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }

    fun destroy() = main.post { runCatching { callBridge?.stop() }; callReply = null; stack.forEach { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; stack.clear(); web = null; container = null }

    /** For the Browser screen: hand the live WebView to a container, and take it back after. */
    fun attachTo(parent: ViewGroup) {
        val v = web ?: return
        container = parent; touch()
        (v.parent as? ViewGroup)?.removeView(v)
        parent.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    fun detachFrom(parent: ViewGroup) {
        if (container === parent) container = null
        touch()
        web?.let { if (it.parent === parent) { parent.removeView(it); layoutOffscreen(it) } }
    }

    private suspend fun <T> onMain(block: (WebView, (T) -> Unit) -> Unit): T? = withTimeoutOrNull(25_000) {
        suspendCancellableCoroutine { cont ->
            main.post {
                val w = web
                if (w == null) cont.resume(null) else block(w) { if (cont.isActive) cont.resume(it) }
            }
        }
    }

    suspend fun goto(url: String): PageState {
        val target = if (url.startsWith("http") || url.startsWith("about:")) url else "https://$url"
        val done = CompletableDeferred<Unit>().also { pageDone = it }
        onMain<Unit> { w, cb -> w.loadUrl(target); cb(Unit) }
        withTimeoutOrNull(20_000) { done.await() }
        kotlinx.coroutines.delay(600) // let late scripts render
        return _page.value
    }

    suspend fun back(): PageState {
        onMain<Unit> { w, cb -> if (w.canGoBack()) w.goBack(); cb(Unit) }
        kotlinx.coroutines.delay(1200); return _page.value
    }

    /** Evaluate JS that returns a JSON-able value; returns the JSON string. */
    suspend fun js(expr: String): String = onMain<String> { w, cb ->
        w.evaluateJavascript("(function(){try{return JSON.stringify($expr)}catch(e){return JSON.stringify('ERR '+e)}})()") { cb(it ?: "null") }
    }?.let { raw -> runCatching { org.json.JSONTokener(raw).nextValue().toString() }.getOrDefault(raw) } ?: "timeout"

    /** Visible text of the page, for judging whether the site let us in. */
    suspend fun visibleText(): String = com.past9.phoneaos.connections.PageJs.text(js("(document.body&&document.body.innerText||'').slice(0,3000)")).let { if (it == "timeout") "" else it }

    /** This engine as the adaptive opener sees it. */
    val port: SitePort get() = object : SitePort {
        override val desktop get() = this@BrowserEngine.desktop
        override suspend fun setDesktop(on: Boolean) = this@BrowserEngine.setDesktop(on)
        override suspend fun load(url: String): Loaded {
            val before = navSeq
            goto(url)
            // goto returns when ANY page finishes, which can be the one that was already loading. Wait for the page just asked for.
            val end = System.currentTimeMillis() + 25_000
            while ((navSeq == before || _page.value.loading) && System.currentTimeMillis() < end) kotlinx.coroutines.delay(250)
            kotlinx.coroutines.delay(800)
            var text = visibleText()
            // Heavy single-page sites draw late: give an empty page one more chance before calling it a refusal.
            if (text.trim().length < 25 && lastStatus == null) { kotlinx.coroutines.delay(3_500); text = visibleText() }
            val p = _page.value
            return Loaded(p.url, p.title, lastStatus, lastError, text)
        }
        override suspend fun snapshot() = this@BrowserEngine.snapshot()
    }

    /** Number every visible interactive element and return a compact, readable outline of the page. */
    suspend fun snapshot(maxChars: Int = 14_000): String {
        val raw = js(SNAPSHOT_JS)
        val note = notice?.let { "NOTE: $it\n\n" }.orEmpty()
        return note + runCatching {
            val o = JSONObject(raw)
            buildString {
                appendLine("URL: ${o.optString("url")}"); appendLine("Title: ${o.optString("title")}")
                appendLine("\nInteractive (use the number as ref):"); appendLine(o.optString("els"))
                appendLine("\nText:"); append(o.optString("text"))
            }.take(maxChars)
        }.getOrDefault(raw.take(maxChars))
    }

    /**
     * Click like a finger does: find the element (by ref, selector or visible text, through shadow
     * roots and iframes), scroll it into view, then send a real touch at its centre. Sites that
     * ignore synthetic JS clicks (React sign-in forms) react to this. JS click is the fallback.
     */
    suspend fun click(ref: String?, selector: String?, text: String?): String {
        val found = js("""(()=>{
            const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(e=>{ if(e.shadowRoot) roots.push(e.shadowRoot) });
            const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]);
            let e=null; const ref=${q(ref)}, sel=${q(selector)}, txt=${q(text)};
            if(ref) e=qa('[data-agent-ref="'+ref+'"]')[0];
            if(!e && sel) e=qa(sel)[0];
            if(!e && txt){ const all=qa('a,button,[role=button],[role=link],[role=option],input[type=submit],input[type=button],label,summary,[onclick],div,span');
              const t=txt.toLowerCase(); const lab=x=>(x.getAttribute&&x.getAttribute('aria-label')||x.innerText||x.value||'').trim().toLowerCase();
              e=all.find(x=>lab(x)===t) || all.find(x=>lab(x).includes(t)&&lab(x).length<t.length+40); }
            if(!e) return {ok:false};
            e.scrollIntoView({block:'center',inline:'center'});
            const r=e.getBoundingClientRect();
            window.__agentEl=e;
            return {ok:true,x:r.left+r.width/2,y:r.top+r.height/2,dis:!!(e.disabled||e.getAttribute('aria-disabled')==='true'),label:(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().slice(0,60),tag:e.tagName.toLowerCase(),vw:window.innerWidth}
        })()""")
        val o = runCatching { JSONObject(found) }.getOrNull() ?: return "no match"
        if (!o.optBoolean("ok")) return "no match"
        if (o.optBoolean("dis")) return "that ${o.optString("tag")} is disabled; something on the page still needs filling in"
        val tapped = tap(o.getDouble("x"), o.getDouble("y"), o.optDouble("vw", 0.0))
        if (!tapped) js("(()=>{const e=window.__agentEl;if(e){e.focus&&e.focus();e.click();}return 1})()")
        kotlinx.coroutines.delay(1500)
        return "clicked ${o.optString("tag")} ${o.optString("label")}"
    }

    /** A real touch: DOWN then UP at CSS-pixel coordinates, converted to view pixels. */
    private suspend fun tap(cssX: Double, cssY: Double, viewportCss: Double): Boolean = onMain<Boolean> { w, cb ->
        if (w.width <= 0 || viewportCss <= 0) { cb(false); return@onMain }
        val scale = w.width / viewportCss
        val x = (cssX * scale).toFloat(); val y = (cssY * scale).toFloat()
        val t = android.os.SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
        val up = android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_UP, x, y, 0)
        down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        val ok = w.dispatchTouchEvent(down) and w.dispatchTouchEvent(up)
        down.recycle(); up.recycle(); cb(ok)
    } ?: false

    suspend fun type(ref: String?, selector: String?, value: String, submit: Boolean): String = js("""(()=>{
        const roots=[document]; for(let i=0;i<roots.length&&i<40;i++) roots[i].querySelectorAll('*').forEach(x=>{ if(x.shadowRoot) roots.push(x.shadowRoot) });
        const qa=s=>roots.flatMap(r=>[...r.querySelectorAll(s)]);
        let e=null; const ref=${q(ref)}, sel=${q(selector)};
        if(ref) e=qa('[data-agent-ref="'+ref+'"]')[0];
        if(!e && sel) e=qa(sel)[0];
        if(!e) e=document.activeElement&&/INPUT|TEXTAREA/.test(document.activeElement.tagName)?document.activeElement:null;
        if(!e) return 'no match';
        e.scrollIntoView({block:'center'}); e.focus(); e.dispatchEvent(new FocusEvent('focus',{bubbles:true}));
        const v=${q(value)};
        if(e.isContentEditable){ document.execCommand('selectAll'); document.execCommand('insertText',false,v); }
        else {
          const proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
          const setter=Object.getOwnPropertyDescriptor(proto,'value');
          // React tracks the last value it saw; set through the native setter so it notices the change.
          setter.set.call(e,'');
          for(const ch of v){ e.dispatchEvent(new KeyboardEvent('keydown',{key:ch,bubbles:true})); setter.set.call(e,e.value+ch);
            e.dispatchEvent(new InputEvent('input',{bubbles:true,data:ch,inputType:'insertText'})); e.dispatchEvent(new KeyboardEvent('keyup',{key:ch,bubbles:true})); }
        }
        e.dispatchEvent(new Event('change',{bubbles:true})); e.dispatchEvent(new FocusEvent('blur',{bubbles:true}));
        if(${submit}){ const k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}; e.dispatchEvent(new KeyboardEvent('keydown',k)); e.dispatchEvent(new KeyboardEvent('keypress',k)); e.dispatchEvent(new KeyboardEvent('keyup',k));
          if(e.form){ const b=e.form.querySelector('[type=submit],button:not([type=button])'); if(b) b.click(); else if(e.form.requestSubmit) e.form.requestSubmit(); } }
        return 'typed into '+e.tagName.toLowerCase();
    })()""").also { if (submit) kotlinx.coroutines.delay(2500) }

    suspend fun pressKey(key: String): String = js("""(()=>{const e=document.activeElement||document.body;const k={key:${q(key)},code:${q(key)},bubbles:true,keyCode:${q(key)}==='Enter'?13:${q(key)}==='Tab'?9:${q(key)}==='Escape'?27:0};
        e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
        if(${q(key)}==='Enter'&&e.form){const b=e.form.querySelector('[type=submit],button:not([type=button])'); if(b) b.click();}
        return 'pressed '+${q(key)}})()""").also { kotlinx.coroutines.delay(1200) }

    /** Wait (up to [seconds]) until the page shows some text, e.g. after a slow sign-in step. */
    suspend fun waitForText(text: String, seconds: Int): Boolean {
        repeat(seconds * 2) {
            if (js("(document.body?document.body.innerText:'').toLowerCase().includes(${q(text.lowercase())})") == "true") return true
            kotlinx.coroutines.delay(500)
        }
        return false
    }

    suspend fun scroll(down: Boolean): String = js("(()=>{window.scrollBy(0, ${if (down) 1 else -1}*window.innerHeight*0.85);return window.scrollY})()")

    /** Render the page into a PNG under the app's cache dir. */
    suspend fun screenshot(): File? = onMain<File?> { w, cb ->
        val bmp = Bitmap.createBitmap(w.width.coerceAtLeast(1), w.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        w.draw(Canvas(bmp))
        val f = File(context.cacheDir, "browser/shot-${System.currentTimeMillis()}.png").apply { parentFile?.mkdirs() }
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        cb(f)
    }

    private fun q(s: String?) = if (s.isNullOrEmpty()) "null" else JSONObject.quote(s)

    companion object {
        val SNAPSHOT_JS = """(()=>{
          const vis=e=>{const r=e.getBoundingClientRect();const s=getComputedStyle(e);return r.width>1&&r.height>1&&s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0'};
          const sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],[role=switch],[role=combobox],[contenteditable=true],[tabindex]:not([tabindex="-1"]),summary,label[for],[onclick]';
          let n=0; const out=[];
          // Walk the page, open shadow roots and same-origin iframes: modern sign-in pages hide buttons in all three.
          const roots=[document]; const seen=new Set();
          const collect=(root)=>{
            root.querySelectorAll('*').forEach(e=>{ if(e.shadowRoot&&!seen.has(e.shadowRoot)){seen.add(e.shadowRoot);roots.push(e.shadowRoot)} if(e.tagName==='IFRAME'){try{const d=e.contentDocument;if(d&&!seen.has(d)){seen.add(d);roots.push(d)}}catch(_){}} });
          };
          for(let i=0;i<roots.length&&i<40;i++) collect(roots[i]);
          const cands=[];
          roots.forEach(r=>{ r.querySelectorAll(sel).forEach(e=>cands.push(e)); r.querySelectorAll('div,span,li').forEach(e=>{ if(getComputedStyle(e).cursor==='pointer'&&!e.closest(sel)&&e.innerText&&e.innerText.trim().length<60&&e.children.length<4) cands.push(e) }) });
          cands.forEach(e=>{ if(!vis(e)||n>=180) return; n++; e.setAttribute('data-agent-ref',String(n));
            const tag=e.tagName.toLowerCase(); const type=e.getAttribute('type');
            const label=(e.getAttribute('aria-label')||e.innerText||e.value||e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('name')||'').trim().replace(/\s+/g,' ').slice(0,80);
            const href=tag==='a'?(' -> '+(e.getAttribute('href')||'').slice(0,80)):'';
            const off=(e.disabled||e.getAttribute('aria-disabled')==='true')?' (disabled)':'';
            out.push('['+n+'] '+tag+(type?'('+type+')':'')+' "'+label+'"'+href+off);
          });
          const text=(document.body?document.body.innerText:'').replace(/\n{3,}/g,'\n\n').slice(0,9000);
          return {url:location.href,title:document.title,els:out.join('\n'),text};
        })()"""
    }
}

/**
 * Pages in the agent's browser can "send notifications". They land in the same store as phone
 * notifications (app "web:<site>"), so notification routines fire on them. Only while the page is
 * open in the agent's browser: WebView has no push service for closed sites.
 */
internal class WebNotifications(private val context: Context) {
    fun receive(origin: android.net.Uri, mainFrame: Boolean, payload: String) {
        val host = sourceHost(origin, mainFrame) ?: return
        if (payload.length > 16_384) return
        val data = runCatching { org.json.JSONObject(payload) }.getOrNull() ?: return
        val title = data.optString("title").take(500)
        val body = data.optString("body").take(4000)
        val g = com.past9.phoneaos.App.graph(context)
        g.scope.launch {
            val pkg = "web:$host"
            val dao = g.db.notifications()
            if (dao.dupes(pkg, title, body, System.currentTimeMillis() - 600_000) > 0) return@launch
            dao.insert(com.past9.phoneaos.data.NotificationRow(pkg = pkg, app = host, title = title, text = body, postedAt = System.currentTimeMillis()))
            g.db.triggers().list().filter { it.enabled && it.kind == "notification" }.forEach { t ->
                val (who, word) = t.spec.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                val site = who.removePrefix("web:").lowercase()
                if ((who == pkg || site.equals(host, ignoreCase = true) || (site.isNotBlank() && host.endsWith(".$site", ignoreCase = true))) && (word.isBlank() || title.contains(word, true) || body.contains(word, true)))
                    com.past9.phoneaos.triggers.Routines.runNow(context, t.id, "A web notification just arrived from $host: \"$title: ${body.take(400)}\". ")
            }
        }
    }

    companion object {
        fun sourceHost(origin: android.net.Uri, mainFrame: Boolean): String? {
            if (!mainFrame || origin.scheme !in setOf("https", "http")) return null
            val host = origin.host?.lowercase()?.takeIf(String::isNotBlank) ?: return null
            return when {
                origin.port == -1 -> host
                origin.scheme == "https" && origin.port == 443 -> host
                origin.scheme == "http" && origin.port == 80 -> host
                else -> "$host:${origin.port}"
            }
        }

        val SHIM = """
            (function(){ if (window.top !== window || window.__aosNotif || typeof __aosWeb === 'undefined') return; window.__aosNotif = 1;
              function send(t, o){ o = o || {}; try { __aosWeb.postMessage(JSON.stringify({title: String(t || '').slice(0, 500), body: String(o.body || '').slice(0, 4000)})); } catch (e) {} }
              function N(t, o){ send(t, o); this.title = t; this.body = (o && o.body) || ''; this.close = function(){}; this.addEventListener = function(){}; this.removeEventListener = function(){}; }
              N.permission = 'granted';
              N.requestPermission = function(cb){ if (cb) cb('granted'); return Promise.resolve('granted'); };
              window.Notification = N;
              if (window.ServiceWorkerRegistration) ServiceWorkerRegistration.prototype.showNotification = function(t, o){ send(t, o); return Promise.resolve(); };
              if (navigator.permissions && navigator.permissions.query) { var q = navigator.permissions.query.bind(navigator.permissions);
                navigator.permissions.query = function(d){ return d && d.name === 'notifications' ? Promise.resolve({ state: 'granted', onchange: null }) : q(d); }; }
            })();
        """.trimIndent()
    }
}
