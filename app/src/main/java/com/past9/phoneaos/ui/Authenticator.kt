package com.past9.phoneaos.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Base64
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.past9.phoneaos.App
import com.past9.phoneaos.BuildConfig
import com.past9.phoneaos.R
import com.past9.phoneaos.auth.AuthVault
import com.past9.phoneaos.auth.OtpAccount
import com.past9.phoneaos.auth.OtpAlgorithm
import com.past9.phoneaos.auth.OtpParse
import com.past9.phoneaos.auth.OtpProblem
import com.past9.phoneaos.auth.OtpUri
import com.past9.phoneaos.auth.Totp
import com.past9.phoneaos.auth.VaultRow
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.vaultgate.VaultGateKey
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The signed side of the Vault's authenticator (0.15.129, unchanged in strength): a locked item's code, and renaming or
 * removing a Vault account, each need a challenge from the computer signed by this phone's Keystore key behind the
 * biometric prompt. [unlock] is the older computers' whole-list unlock, kept as the fallback when the paired list
 * answers with a challenge.
 */
private class AuthenticatorClient(private val remote: RemoteSession, private val context: Context) {
    var session by mutableStateOf<String?>(null)
        private set
    var pendingSetupCode by mutableStateOf<String?>(null)
        private set

    private suspend fun call(action: String, args: JSONObject, timeout: Long = 30_000): Any? =
        remote.call("vault.totp.$action", listOf(args), timeout)

    suspend fun unlock(): List<VaultRow> {
        val args = JSONObject()
        var challenge = call("list", args) as JSONObject
        if (challenge.optBoolean("needsEnrolment")) {
            enroll()
            challenge = call("list", args) as JSONObject
        }
        val payload = challenge.getString("challenge")
        val proof = sign(payload, "authenticator-list", "Authenticator", "authenticator")
        val accounts = rows(call("list", proof))
        session = proof.getString("nonce")
        return accounts
    }

    suspend fun enroll() {
        val challenge = (call("enrol", JSONObject()) as JSONObject).getString("challenge")
        VaultGateLogic.parseEnrol(challenge).getOrThrow()
        val key = VaultGateKey.publicKey() ?: VaultGateKey.create()
        val setupCode = VaultGateLogic.keyCode(key)
        pendingSetupCode = setupCode
        try {
            val signed = context.signField(challenge, "Set up Authenticator · $setupCode", "authenticator")
            val reply = call("enrol", JSONObject()
                .put("nonce", JSONObject(challenge.substringAfter('\n')).getString("nonce"))
                .put("publicKey", Base64.encodeToString(key, Base64.NO_WRAP))
                .put("signature", signed), 125_000) as JSONObject
            check(reply.optBoolean("enrolled"))
        } finally {
            pendingSetupCode = null
        }
    }

    suspend fun refresh(): List<VaultRow>? {
        val ticket = session ?: return null
        val reply = call("list", JSONObject().put("session", ticket))
        if (session != ticket || reply !is JSONArray) { session = null; return null }
        return rows(reply)
    }

    suspend fun account(action: String, account: VaultRow, name: String = ""): Any? {
        val args = JSONObject().put("ref", account.ref)
        if (action == "rename") args.put("name", name)
        val challenge = (call(action, args) as JSONObject).getString("challenge")
        val proof = sign(challenge, "authenticator-$action", account.name, null, name)
        return call(action, args.put("nonce", proof.getString("nonce")).put("signature", proof.getString("signature")))
    }

    suspend fun reveal(account: VaultRow): VaultRow = rows(account("list", account)).single()

    private suspend fun sign(payload: String, action: String, label: String, id: String?, name: String = ""): JSONObject {
        val challenge = VaultGateLogic.parse(payload, System.currentTimeMillis()).getOrThrow()
        require(challenge.kind == "use" && challenge.action == action && challenge.itemName == label &&
            challenge.host == "Authenticator" && challenge.fields == listOf("totp") &&
            (id == null || challenge.itemId == id) && (action != "authenticator-rename" || challenge.purpose == name))
        return JSONObject().put("nonce", challenge.nonce)
            .put("signature", context.signField(payload, label, action))
    }

    /** Saved logins (names, sites, usernames; never a password). Null when the computer predates the Passwords tab. */
    suspend fun logins(): List<LoginRow>? {
        val reply = runCatching { remote.call("vault.login.list", listOf(JSONObject()), 20_000) }
        reply.exceptionOrNull()?.let { e -> if (e.message.orEmpty().contains("not available on this device", true)) return null else throw e }
        return LoginRow.parse(reply.getOrNull() as JSONArray)
    }

    /**
     * One password, after a fresh fingerprint: the computer sends a one-use challenge for this login, the phone's
     * Keystore key signs it behind the biometric prompt, and only then does the computer answer with the password.
     */
    suspend fun password(row: LoginRow): String {
        suspend fun ask() = remote.call("vault.login.reveal", listOf(JSONObject().put("id", row.id)), 30_000) as JSONObject
        var reply = ask()
        if (reply.optBoolean("needsEnrolment")) { enroll(); reply = ask() }
        val payload = reply.getString("challenge")
        val c = VaultGateLogic.parse(payload, System.currentTimeMillis()).getOrThrow()
        require(c.kind == "use" && c.action == "passwords-reveal" && c.itemId == row.id && c.fields == listOf("password")) { "Unexpected challenge." }
        val signature = context.signField(payload, row.title, "passwords-reveal")
        val out = remote.call("vault.login.reveal", listOf(JSONObject().put("id", row.id).put("nonce", c.nonce).put("signature", signature)), 30_000) as JSONObject
        return out.getString("password")
    }

    private fun rows(result: Any?): List<VaultRow> = VaultRow.parse(result as JSONArray, System.currentTimeMillis())
}

/**
 * Authenticator (0.15.130). Opens at once from the encrypted cache (phone accounts make their own codes locally, RFC
 * 6238; Vault-only accounts tick from code/next_code), then refreshes from the computer in the background. The lock is
 * optional and off by default. FLAG_SECURE stays on: codes never show in screenshots or Recents.
 */
@Composable
internal fun AuthenticatorScreen(remote: RemoteSession?, onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val reduce = reducedMotion()
    val scope = rememberCoroutineScope()
    // Debug builds only: `run-as <pkg> sh -c 'echo "demo list" > files/auth-shots'` turns on sample data and lets the
    // screen be screenshotted (no FLAG_SECURE). Release builds never read it.
    val shots = remember { if (BuildConfig.DEBUG) runCatching { java.io.File(context.filesDir, "auth-shots").takeIf { it.exists() }?.readText()?.trim()?.split(Regex("\\s+")) }.getOrNull() else null }

    DisposableEffect(context) {
        val window = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = (window?.attributes?.flags ?: 0) and secure != 0
        if (shots == null) window?.addFlags(secure)
        onDispose { if (!alreadySecure) window?.clearFlags(secure) }
    }

    val state by AuthVault.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        when (shots?.firstOrNull()) {
            "demo" -> AuthVault.demo(demoAccounts(), demoVault())
            "empty" -> AuthVault.demo(emptyList(), emptyList())
            else -> AuthVault.warm(context)
        }
    }
    val client = remember(remote) { remote?.let { AuthenticatorClient(it, context) } }
    var unlocked by rememberSaveable { mutableStateOf(false) }
    val gated = state.loaded && state.lockOn && !unlocked && !state.demo
    val view2 = shots?.getOrNull(1).orEmpty()
    var page by rememberSaveable { mutableStateOf(if (view2 == "scan") "scan" else "list") }
    var sheet by rememberSaveable { mutableStateOf(view2.takeIf { it in setOf("add", "manual", "settings", "account", "login") }.orEmpty()) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var copiedKey by remember { mutableStateOf<String?>(null) }
    var highlightKey by remember { mutableStateOf<String?>(null) }
    var revealed by remember { mutableStateOf(mapOf<String, VaultRow>()) }
    var tab by rememberSaveable { mutableIntStateOf(if (shots?.contains("passwords") == true || view2 == "login") 1 else 0) }
    var logins by remember { mutableStateOf<LoginsState>(LoginsCache.rows?.let { LoginsState.Ready(it) } ?: LoginsState.Loading) }
    var loginsTick by remember { mutableIntStateOf(0) }
    var loginKey by rememberSaveable { mutableStateOf<String?>(null) }
    var passwords by remember { mutableStateOf(mapOf<String, String>()) }
    var pwBusy by remember { mutableStateOf<String?>(null) }
    var pwCopied by remember { mutableStateOf<Pair<String, String>?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val listState = rememberLazyListState()

    // One clock for every card, on the second boundary, only while the screen is in front.
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { now = System.currentTimeMillis(); delay(1_000L - now % 1_000L + 5L) }
        }
    }
    // Leaving the app locks it again (when the lock is on) and forgets anything revealed.
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { unlocked = false; revealed = emptyMap(); copiedKey = null; passwords = emptyMap(); pwCopied = null } }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // Background refresh: at once, then when the soonest Vault cycle ends, and on every return to the app.
    LaunchedEffect(remote, gated, state.demo) {
        if (gated || state.demo) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                AuthVault.refresh(context, remote)
                val c = client
                if (c?.session != null && AuthVault.state.value.vaultNeedsUnlock) runCatching { c.refresh() }.getOrNull()?.let { AuthVault.setVault(context, it) }
                val t = System.currentTimeMillis()
                val next = AuthVault.state.value.vault.filterNot { it.locked }.minOfOrNull { it.expiresAt(t) - t + 400L }
                delay((next ?: 30_000L).coerceIn(3_000L, 30_000L))
            }
        }
    }

    fun gateUnlock() {
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isDeviceSecure != true) { unlocked = true; return }
        val b = BiometricPrompt.Builder(context).setTitle(context.getString(R.string.auth_unlock_prompt))
        when {
            Build.VERSION.SDK_INT >= 30 -> b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            Build.VERSION.SDK_INT == 29 -> @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            else -> b.setNegativeButton(context.getString(android.R.string.cancel), context.mainExecutor) { _, _ -> }
        }
        runCatching {
            b.build().authenticate(CancellationSignal(), context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { unlocked = true }
            })
        }.onFailure { unlocked = true }
    }
    LaunchedEffect(gated) { if (gated) gateUnlock() }

    // Passwords: the list (no secrets) arrives on first visit to the tab, then refreshes in the background.
    LaunchedEffect(tab, loginsTick, gated, client) {
        if (tab != 1 || gated) return@LaunchedEffect
        if (shots != null) { logins = if (shots.firstOrNull() == "empty") LoginsState.Ready(emptyList()) else LoginsState.Ready(demoLogins()); return@LaunchedEffect }
        val c = client ?: run { if (LoginsCache.rows == null) logins = LoginsState.Offline; return@LaunchedEffect }
        if (logins !is LoginsState.Ready) logins = LoginsState.Loading
        runCatching { c.logins() }.onSuccess { rows ->
            logins = if (rows == null) LoginsState.OldComputer else { LoginsCache.rows = rows; LoginsState.Ready(rows) }
        }.onFailure { if (it !is kotlinx.coroutines.CancellationException && logins !is LoginsState.Ready) logins = LoginsState.Offline }
    }
    // A shown password hides itself after 30 seconds.
    LaunchedEffect(passwords) { if (passwords.isNotEmpty()) { delay(30_000); passwords = emptyMap() } }
    LaunchedEffect(pwCopied) { if (pwCopied != null) { delay(1_800); pwCopied = null } }

    fun withPassword(row: LoginRow, then: (String) -> Unit) {
        passwords[row.id]?.let { then(it); return }
        val c = client ?: return
        if (pwBusy != null) return
        pwBusy = row.id
        scope.launch {
            runCatching { c.password(row) }.onSuccess(then).onFailure {
                if (it !is kotlinx.coroutines.CancellationException && it.message != null) {
                    view.rejectHaptic()
                    AppNotice.say(context.getString(if (it.message.orEmpty().contains("locked", true)) R.string.pw_reveal_locked else R.string.pw_reveal_failed))
                }
            }
            pwBusy = null
        }
    }
    fun copyPassword(row: LoginRow) = withPassword(row) { context.copyField(it); view.confirmHaptic(); pwCopied = row.id to "pass" }
    fun revealPassword(row: LoginRow) = withPassword(row) { passwords = passwords + (row.id to it) }
    fun copyUsername(row: LoginRow) { context.copyField(row.username); view.confirmHaptic(); pwCopied = row.id to "user" }

    val items = remember(state) { (state.local.map { AuthItem.Phone(it) } + state.vaultOnly.map { AuthItem.Vault(it) }).sortedBy { it.title.lowercase() } }
    val shown = remember(items, query) {
        val q = query.trim()
        if (q.isEmpty()) items else items.filter { it.title.contains(q, true) || it.sub.contains(q, true) }
    }
    val loginRows = (logins as? LoginsState.Ready)?.rows.orEmpty()
    val shownLogins = remember(loginRows, query) { val q = query.trim(); if (q.isEmpty()) loginRows else loginRows.filter { it.matches(q) } }
    LaunchedEffect(view2, loginRows) { if (view2 == "login" && loginKey == null) loginKey = loginRows.firstOrNull()?.id }
    LaunchedEffect(view2, items) { if (view2 == "account" && selectedKey == null) selectedKey = items.firstOrNull()?.key }

    fun problemFor(p: OtpProblem): ScanVerdict.Problem = when (p) {
        OtpProblem.NOT_OTP -> ScanVerdict.Problem(Icons.Rounded.QrCode2, context.getString(R.string.auth_err_not_otp_title), context.getString(R.string.auth_err_not_otp))
        OtpProblem.HOTP -> ScanVerdict.Problem(Icons.Rounded.Pin, context.getString(R.string.auth_err_hotp_title), context.getString(R.string.auth_err_hotp))
        OtpProblem.BAD_SECRET -> ScanVerdict.Problem(Icons.Rounded.BrokenImage, context.getString(R.string.auth_err_secret_title), context.getString(R.string.auth_err_secret))
        OtpProblem.BAD_MIGRATION, OtpProblem.EMPTY_MIGRATION -> ScanVerdict.Problem(Icons.Rounded.SwapHoriz, context.getString(R.string.auth_err_migration_title), context.getString(R.string.auth_err_migration))
    }

    suspend fun addAccounts(list: List<OtpAccount>, skipped: Int): ScanVerdict {
        return when (val r = AuthVault.add(context, list)) {
            AuthVault.Added.Duplicate -> ScanVerdict.Problem(Icons.Rounded.ContentCopy, context.getString(R.string.auth_err_dup_title), context.getString(R.string.auth_err_dup))
            is AuthVault.Added.Ok -> {
                val res = context.resources
                val first = r.accounts.first()
                AppNotice.say(buildString {
                    append(if (r.accounts.size == 1 && list.size == 1) context.getString(R.string.auth_added, first.title) else res.getQuantityString(R.plurals.auth_imported, r.accounts.size, r.accounts.size))
                    if (skipped > 0) append(". ").append(res.getQuantityString(R.plurals.auth_imported_skipped, skipped, skipped))
                })
                highlightKey = "p:" + first.id
                // Send to the Vault without holding anything up; a failure stays queued for the next refresh.
                App.graph(context).scope.launch { runCatching { AuthVault.refresh(context, remote) } }
                ScanVerdict.Done
            }
        }
    }

    suspend fun addText(text: String): ScanVerdict = when (val p = OtpUri.parse(text, System.currentTimeMillis())) {
        is OtpParse.Bad -> problemFor(p.problem)
        is OtpParse.Ok -> addAccounts(p.accounts, p.skipped)
    }

    LaunchedEffect(highlightKey, items) {
        val k = highlightKey ?: return@LaunchedEffect
        val i = items.indexOfFirst { it.key == k }
        if (i >= 0 && query.isBlank()) runCatching { listState.animateScrollToItem(i + 1) }
        delay(2_400)
        highlightKey = null
    }

    fun copy(item: AuthItem) {
        val t = System.currentTimeMillis()
        val code = if (item is AuthItem.Vault && item.r.locked) revealed[item.key]?.codeAt(t).orEmpty() else item.codeAt(t)
        if (code.isEmpty()) {
            if (item is AuthItem.Vault && item.r.locked) client?.let { c ->
                scope.launch {
                    runCatching { c.reveal(item.r) }.onSuccess { row ->
                        revealed = revealed + (item.key to row)
                        row.codeAt(System.currentTimeMillis()).takeIf { it.isNotEmpty() }?.let { context.copyField(it); view.confirmHaptic(); copiedKey = item.key }
                    }.onFailure { if (it !is kotlinx.coroutines.CancellationException) AppNotice.say(context.getString(R.string.auth_copy_failed)) }
                }
            }
            return
        }
        context.copyField(code)
        view.confirmHaptic()
        copiedKey = item.key
    }
    LaunchedEffect(copiedKey) { if (copiedKey != null) { delay(1_600); copiedKey = null } }

    fun startScan() { sheet = ""; page = "scan" }
    fun paste() {
        sheet = ""
        val text = clipboardText(context)
        if (text == null || !OtpUri.isOtp(text)) { AppNotice.say(context.getString(R.string.auth_paste_nothing)); return }
        scope.launch { (addText(text) as? ScanVerdict.Problem)?.let { AppNotice.say(it.title + ". " + it.line) } }
    }

    BackHandler(page == "scan") { page = "list" }

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.auth_back)) }
                Spacer(Modifier.weight(1f))
                if (state.lockOn && !gated) IconButton(onClick = { unlocked = false }) { Icon(Icons.Rounded.Lock, stringResource(R.string.auth_lock_now)) }
                if (!gated) IconButton(onClick = { sheet = "settings" }) { Icon(Icons.Rounded.Tune, stringResource(R.string.auth_settings)) }
            }
            if (gated) AuthLockGate(reduce, ::gateUnlock)
            else LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 132.dp)) {
                item("header") { if (tab == 0) AuthHeader(items.size, state.pending) else PasswordsHeader(loginRows.size) }
                item("tabs") { AuthTabs(tab, { tab = it }) }
                if (items.size + loginRows.size > 5) item("search") {
                    AppTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), singleLine = true,
                        placeholder = { Text(stringResource(R.string.pw_search)) }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (query.isNotEmpty()) { { IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.auth_close)) } } } else null,
                        shape = RoundedCornerShape(50))
                }
                if (tab == 1) {
                    when (val ls = logins) {
                        LoginsState.Loading -> item("pw-loading") { LoginSkeleton(reduce) }
                        LoginsState.Offline, LoginsState.OldComputer -> item("pw-empty") { PasswordsEmpty(ls, reduce, { loginsTick++ }, Modifier.padding(top = 8.dp)) }
                        is LoginsState.Ready -> {
                            if (ls.rows.isEmpty()) item("pw-empty") { PasswordsEmpty(ls, reduce, { loginsTick++ }, Modifier.padding(top = 8.dp)) }
                            if (query.isNotBlank() && shownLogins.isEmpty()) item("pw-nomatch") {
                                Text(stringResource(R.string.auth_no_match, query.trim()), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
                                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(top = 32.dp, bottom = 8.dp))
                                if (shown.isNotEmpty()) OtherTabHint(context.resources.getQuantityString(R.plurals.pw_in_codes, shown.size, shown.size)) { tab = 0 }
                            }
                            items(shownLogins, key = { "l:" + it.id }) { row ->
                                LoginCard(row, pwCopied == (row.id to "pass"), pwBusy == row.id, shots == null,
                                    onOpen = { loginKey = row.id; sheet = "login" }, onCopyPassword = { copyPassword(row) },
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).animateItem())
                            }
                        }
                    }
                    return@LazyColumn
                }
                if (state.vaultNeedsUnlock && client != null && client.session == null) item("vault-locked") {
                    VaultLockedBanner(client.pendingSetupCode) {
                        scope.launch {
                            runCatching { client.unlock() }.onSuccess { AuthVault.setVault(context, it) }
                                .onFailure { if (it !is kotlinx.coroutines.CancellationException) AppNotice.say(context.getString(R.string.auth_vault_unlock_failed)) }
                        }
                    }
                }
                if (state.loaded && items.isEmpty()) item("empty") {
                    AuthEmptyState(reduce, ::startScan, { sheet = "manual" }, ::startScan, Modifier.padding(top = 8.dp))
                }
                if (query.isNotBlank() && shown.isEmpty()) item("nomatch") {
                    Text(stringResource(R.string.auth_no_match, query.trim()), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(top = 32.dp, bottom = 8.dp))
                    if (shownLogins.isNotEmpty()) OtherTabHint(context.resources.getQuantityString(R.plurals.pw_in_passwords, shownLogins.size, shownLogins.size)) { tab = 1 }
                }
                items(shown, key = { it.key }) { item ->
                    AccountCard(item, now, copiedKey == item.key, highlightKey == item.key, reduce,
                        revealed[item.key]?.codeAt(now)?.ifEmpty { null }, onCopy = { copy(item) }, onMore = { selectedKey = item.key; sheet = "account" },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).animateItem())
                }
            }
        }

        if (!gated && tab == 0 && items.isNotEmpty()) ExtendedFloatingActionButton(
            text = { Text(stringResource(R.string.auth_add), style = MaterialTheme.typography.titleMedium) },
            icon = { Icon(Icons.Rounded.Add, null) },
            onClick = { sheet = "add" }, expanded = !listState.canScrollBackward,
            containerColor = cs.primary, contentColor = cs.onPrimary, shape = MaterialTheme.shapes.large,
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp).heightIn(min = 64.dp))

        AppNoticeHost(Modifier.align(Alignment.BottomCenter))

        AnimatedVisibility(page == "scan", enter = slideInVertically { it / 3 } + fadeIn(), exit = slideOutVertically { it / 3 } + fadeOut()) {
            AuthScanner(reduce, onClose = { page = "list" }, onManual = { page = "list"; sheet = "manual" }, onText = { addText(it) })
        }
    }

    val selected = items.firstOrNull { it.key == selectedKey }
    val login = loginRows.firstOrNull { it.id == loginKey }
    when (sheet) {
        "login" -> if (login == null) LaunchedEffect(loginKey, logins) { val now = logins; if (loginKey != null && now is LoginsState.Ready && now.rows.none { it.id == loginKey }) sheet = "" } else LoginSheet(login, passwords[login.id] ?: if (shots?.contains("shown") == true) "c0rrect-Horse-battery" else null,
            pwBusy == login.id, pwCopied?.takeIf { it.first == login.id }?.second, shots == null,
            onDismiss = { sheet = "" }, onCopyUsername = { copyUsername(login) }, onReveal = { revealPassword(login) },
            onHide = { passwords = passwords - login.id }, onCopyPassword = { copyPassword(login) })
        "add" -> AuthAddSheet(onDismiss = { sheet = "" }, onScan = ::startScan, onManual = { sheet = "manual" }, onImport = ::startScan, onPaste = ::paste)
        "manual" -> AuthManualSheet(now, reduce, onDismiss = { sheet = "" }, onAdd = { a ->
            scope.launch {
                when (val v = addAccounts(listOf(a), 0)) {
                    ScanVerdict.Done -> sheet = ""
                    is ScanVerdict.Problem -> AppNotice.say(v.title + ". " + v.line)
                }
            }
        }, onLink = { text -> sheet = ""; scope.launch { (addText(text) as? ScanVerdict.Problem)?.let { AppNotice.say(it.title + ". " + it.line) } } })
        "settings" -> AuthSettingsSheet(state, onLock = { on -> AuthVault.setLock(context, on); if (on) unlocked = true },
            onSync = { App.graph(context).scope.launch { AuthVault.refresh(context, remote) } }, onDismiss = { sheet = "" })
        "account" -> if (selected == null) { if (state.loaded && items.isNotEmpty() && selectedKey != null) LaunchedEffect(Unit) { sheet = "" } } else AuthAccountSheet(selected, onDismiss = { sheet = "" }, onRename = { name ->
            sheet = ""
            when (selected) {
                is AuthItem.Phone -> scope.launch { AuthVault.rename(context, selected.a.id, name) }
                is AuthItem.Vault -> scope.launch {
                    runCatching { requireNotNull(client).account("rename", selected.r, name); AuthVault.refresh(context, remote) }
                        .onFailure { if (it !is kotlinx.coroutines.CancellationException) AppNotice.say(context.getString(R.string.auth_rename_failed)) }
                }
            }
        }, onRemove = {
            sheet = ""
            when (selected) {
                is AuthItem.Phone -> scope.launch {
                    AuthVault.remove(context, selected.a.id)
                    // Its copy in the Vault goes too (signed, so it asks for a fingerprint); offline, it stays there.
                    val copy = AuthVault.state.value.vault.firstOrNull { selected.a.sameAs(it.issuer, it.account) }
                    if (copy != null && client != null) runCatching { client.account("remove", copy); AuthVault.forgetVault(context, copy.ref) }
                }
                is AuthItem.Vault -> scope.launch {
                    runCatching { requireNotNull(client).account("remove", selected.r); AuthVault.forgetVault(context, selected.r.ref) }
                        .onFailure { if (it !is kotlinx.coroutines.CancellationException) AppNotice.say(context.getString(R.string.auth_remove_failed)) }
                }
            }
        })
    }
}

/** An older computer that still wants the whole list unlocked with a signature. */
@Composable
private fun VaultLockedBanner(setupCode: String?, onUnlock: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.secondaryContainer, contentColor = cs.onSecondaryContainer, shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(MaterialShapes.Cookie7Sided.toShape()).background(cs.onSecondaryContainer), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Cloud, null, tint = cs.secondaryContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.auth_vault_locked_title), style = MaterialTheme.typography.titleSmall)
                if (setupCode == null) Text(stringResource(R.string.auth_vault_locked_line), style = MaterialTheme.typography.bodySmall)
                else {
                    Text(stringResource(R.string.auth_vault_setup_code), style = MaterialTheme.typography.bodySmall)
                    Text(setupCode, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace), color = cs.primary)
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onUnlock, enabled = setupCode == null, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Fingerprint, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.auth_unlock))
            }
        }
    }
}

// ---- debug screenshots only ---------------------------------------------------------------------

private fun demoKey(seed: String) = java.security.MessageDigest.getInstance("SHA-1").digest(seed.toByteArray())

private fun demoAccounts(): List<OtpAccount> {
    val t = System.currentTimeMillis()
    return listOf(
        OtpAccount("d1", "GitHub", "ayanda@past9.dev", demoKey("gh"), addedAt = t, synced = true),
        OtpAccount("d2", "Google", "ayanda@gmail.com", demoKey("g"), addedAt = t, synced = true),
        OtpAccount("d3", "Cloudflare", "ops@past9.dev", demoKey("cf"), addedAt = t, synced = false),
        OtpAccount("d4", "AWS", "root", demoKey("aws"), OtpAlgorithm.SHA256, 8, 30, addedAt = t, synced = true),
        OtpAccount("d5", "Microsoft", "ayanda@outlook.com", demoKey("ms"), addedAt = t, synced = true),
    )
}

private fun demoVault(): List<VaultRow> {
    val t = System.currentTimeMillis()
    val k = demoKey("hz")
    val step = t / 30_000L
    return listOf(
        VaultRow("v1", "v1", "Hetzner", "Hetzner", "billing", Totp.hotp(k, step, 6, OtpAlgorithm.SHA1), Totp.hotp(k, step + 1, 6, OtpAlgorithm.SHA1), 30, 6, (step + 1) * 30_000L),
        VaultRow("v2", "v2", "Standard Bank", "Standard Bank", "", "", "", 30, 6, (step + 1) * 30_000L),
    )
}

private fun demoLogins(): List<LoginRow> = listOf(
    LoginRow("l1", "GitHub", "github.com", "ayanda@past9.dev", true, true, false),
    LoginRow("l2", "Hetzner Cloud", "console.hetzner.com", "billing@past9.dev", true, false, false),
    LoginRow("l3", "Capitec", "capitecbank.co.za", "ayanda", true, false, true),
    LoginRow("l4", "Vercel", "vercel.com", "ap@guavas.co.uk", true, false, false),
    LoginRow("l5", "Wix", "wix.com", "creek@capecreekcottage.com", true, false, false),
    LoginRow("l6", "Zernio", "zernio.com", "kkronas952", true, false, false),
)

/** The Passwords tab's header: the same voice as the codes header, its own count. */
@Composable
private fun PasswordsHeader(count: Int) {
    val cs = MaterialTheme.colorScheme
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 4.dp, bottom = 16.dp)) {
        Text(stringResource(R.string.pw_eyebrow).uppercase(), style = com.past9.phoneaos.ui.theme.Eyebrow, color = cs.primary)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.auth_title), style = com.past9.phoneaos.ui.theme.AuthType.title, color = cs.onSurface)
        if (count > 0) {
            Spacer(Modifier.height(6.dp))
            Text(res.getQuantityString(R.plurals.pw_count, count, count) + " · " + stringResource(R.string.pw_status), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
    }
}
