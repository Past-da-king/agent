package com.past9.phoneaos.ui

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.util.Base64
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.toShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.past9.phoneaos.R
import com.past9.phoneaos.remote.QrScanner
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.vaultgate.VaultGateKey
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class AuthenticatorAccount(
    val ref: String, val name: String, val issuer: String, val account: String,
    val code: String, val period: Int, val expiresAt: Long,
)

/** Everything the screen draws. [accounts] is null while locked; [now] is on the same clock as expiresAt. */
internal data class AuthenticatorUi(
    val connected: Boolean = true,
    val accounts: List<AuthenticatorAccount>? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val query: String = "",
    val pendingSetupCode: String? = null,
    val now: Long = 0L,
)

internal class AuthenticatorCallbacks(
    val onBack: () -> Unit = {},
    val onUnlock: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    /** Open the add sheet. */
    val onAdd: () -> Unit = {},
    val onLock: () -> Unit = {},
    val onCopy: (AuthenticatorAccount) -> Unit = {},
    /** Open the rename / remove sheet for one account. */
    val onActions: (AuthenticatorAccount) -> Unit = {},
    val onDismissSheet: () -> Unit = {},
    /** Camera access is already granted: show the scanner. */
    val onStartScan: () -> Unit = {},
    /** Read the clipboard into the field and open the paste sheet. */
    val onPasteLink: () -> Unit = {},
    val onAddUri: (String) -> Unit = {},
    /** Open the rename sheet. */
    val onRename: (AuthenticatorAccount) -> Unit = {},
    val onRenameValue: (AuthenticatorAccount, String) -> Unit = { _, _ -> },
    /** Open the remove confirmation. */
    val onAskRemove: (AuthenticatorAccount) -> Unit = {},
    /** Confirmed removal. */
    val onRemove: (AuthenticatorAccount) -> Unit = {},
)

private class AuthenticatorClient(private val remote: RemoteSession, private val context: Context) {
    var session: String? = null
        private set
    var pendingSetupCode by mutableStateOf<String?>(null)
        private set

    private suspend fun call(action: String, args: JSONObject, timeout: Long = 30_000): Any? =
        remote.call("vault.totp.$action", listOf(args), timeout)

    suspend fun unlock(): List<AuthenticatorAccount> {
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

    private suspend fun enroll() {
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

    suspend fun refresh(): List<AuthenticatorAccount>? {
        val ticket = session ?: return null
        val reply = call("list", JSONObject().put("session", ticket))
        if (session != ticket || reply !is JSONArray) return null
        return rows(reply)
    }

    suspend fun add(uri: String) {
        call("add", JSONObject().put("uri", uri).put("session", requireNotNull(session)))
    }

    suspend fun account(action: String, account: AuthenticatorAccount, name: String = ""): Any? {
        val args = JSONObject().put("ref", account.ref)
        if (action == "rename") args.put("name", name)
        val challenge = (call(action, args) as JSONObject).getString("challenge")
        val proof = sign(challenge, "authenticator-$action", account.name, null, name)
        return call(action, args.put("nonce", proof.getString("nonce")).put("signature", proof.getString("signature")))
    }

    suspend fun copyLocked(account: AuthenticatorAccount): String =
        rows(account("list", account)).single().code

    fun lock() { session = null }

    private suspend fun sign(payload: String, action: String, label: String, id: String?, name: String = ""): JSONObject {
        val challenge = VaultGateLogic.parse(payload, System.currentTimeMillis()).getOrThrow()
        require(challenge.kind == "use" && challenge.action == action && challenge.itemName == label &&
            challenge.host == "Authenticator" && challenge.fields == listOf("totp") &&
            (id == null || challenge.itemId == id) && (action != "authenticator-rename" || challenge.purpose == name))
        return JSONObject().put("nonce", challenge.nonce)
            .put("signature", context.signField(payload, label, action))
    }

    private fun rows(result: Any?): List<AuthenticatorAccount> {
        val rows = result as JSONArray
        val now = android.os.SystemClock.elapsedRealtime()
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            AuthenticatorAccount(row.getString("ref"), row.getString("name"), row.getString("issuer"),
                row.getString("account"), row.getString("code"), row.getInt("period"),
                now + row.getInt("remaining_s") * 1_000L)
        }
    }
}

@Composable
internal fun AuthenticatorScreen(remote: RemoteSession?, onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(context) {
        val window = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = (window?.attributes?.flags ?: 0) and secure != 0
        window?.addFlags(secure)
        onDispose { if (!alreadySecure) window?.clearFlags(secure) }
    }
    val client = remember(remote, context) { remote?.let { AuthenticatorClient(it, context) } }
    val scope = rememberCoroutineScope()
    var accounts by remember(client) { mutableStateOf<List<AuthenticatorAccount>?>(null) }
    var busy by remember(client) { mutableStateOf(false) }
    var error by remember(client) { mutableStateOf<String?>(null) }
    var query by remember(client) { mutableStateOf("") }
    var sheet by remember(client) { mutableStateOf("") }
    var selected by remember(client) { mutableStateOf<AuthenticatorAccount?>(null) }
    var value by remember(client) { mutableStateOf("") }
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    var work by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val unlockFailed = stringResource(R.string.auth_error_unlock)
    val addFailed = stringResource(R.string.auth_error_add)
    val copyFailed = stringResource(R.string.auth_error_copy)
    val renameFailed = stringResource(R.string.auth_error_rename)
    val removeFailed = stringResource(R.string.auth_error_remove)
    val cameraNeeded = stringResource(R.string.auth_error_camera)
    val copiedNotice = stringResource(R.string.auth_copied)

    fun lock() {
        work?.cancel()
        client?.lock()
        accounts = null
        selected = null
        sheet = ""
        value = ""
    }

    DisposableEffect(owner, client) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) lock() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); lock() }
    }

    fun run(failure: String, action: suspend (AuthenticatorClient) -> Unit) {
        if (busy || client == null) return
        busy = true
        error = null
        work = scope.launch {
            try {
                action(client)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = failure
            } finally {
                busy = false
            }
        }
    }

    fun unlock() = run(unlockFailed) { accounts = it.unlock() }

    // Drop any line said before this screen opened: it would otherwise appear here late.
    LaunchedEffect(Unit) { AppNotice.text.value = null }
    LaunchedEffect(client) { unlock() }
    LaunchedEffect(client, accounts != null) {
        if (client == null || accounts == null) return@LaunchedEffect
        while (true) {
            delay(250)
            now = android.os.SystemClock.elapsedRealtime()
            if (accounts.orEmpty().any { it.code.isNotEmpty() && now >= it.expiresAt } ||
                now % 5_000L < 250L) {
                accounts = try { client.refresh() } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (accounts == null) {
                    lock()
                    break
                }
            }
        }
    }

    fun add(uri: String) {
        sheet = ""
        value = ""
        run(addFailed) {
            it.add(uri.trim())
            accounts = it.refresh()
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) {
            sheet = "scan"
        } else {
            // Close the add sheet so the error behind it can be read.
            sheet = ""
            error = cameraNeeded
        }
    }

    fun open(next: String, account: AuthenticatorAccount) {
        selected = account
        sheet = next
    }

    val callbacks = AuthenticatorCallbacks(
        onBack = onBack,
        onUnlock = { unlock() },
        onQuery = { query = it },
        onAdd = { sheet = "add" },
        onLock = { lock() },
        onCopy = { account ->
            run(copyFailed) {
                val code = if (account.code.isEmpty()) it.copyLocked(account) else account.code
                if (code.isNotEmpty()) {
                    context.copyField(code)
                    AppNotice.say(copiedNotice)
                }
            }
        },
        onActions = { open("actions", it) },
        onDismissSheet = { sheet = ""; value = "" },
        onStartScan = { sheet = "scan" },
        onPasteLink = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val copied = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.trim()
            value = copied?.takeIf { isSetupUri(it.toString()) }?.toString().orEmpty()
            sheet = "paste"
        },
        onAddUri = { add(it) },
        onRename = { value = it.name; open("rename", it) },
        onRenameValue = { account, name ->
            sheet = ""
            value = ""
            run(renameFailed) { it.account("rename", account, name); accounts = it.refresh() }
        },
        onAskRemove = { open("remove", it) },
        onRemove = { account ->
            sheet = ""
            run(removeFailed) { it.account("remove", account); accounts = it.refresh() }
        },
    )

    AuthenticatorContent(
        AuthenticatorUi(remote != null, accounts, busy, error, query, client?.pendingSetupCode, now),
        callbacks,
    )

    if (sheet.isNotEmpty()) AuthenticatorSheets(
        sheet = sheet,
        account = selected,
        value = value,
        cb = callbacks,
        onValue = { value = it },
        onCameraPermissionNeeded = { camera.launch(Manifest.permission.CAMERA) },
        onScanResult = { uri -> if (sheet == "scan" && isSetupUri(uri)) add(uri) },
    )
}

private fun isSetupUri(text: String) = text.startsWith("otpauth://") || text.startsWith("otpauth-migration://")

/** "123456" reads as "123 456". A code that already has a space is left as it came. */
private fun groupedCode(code: String) =
    if (code.length < 2 || ' ' in code) code else code.chunked((code.length + 1) / 2).joinToString(" ")

@Composable
internal fun AuthenticatorContent(ui: AuthenticatorUi, cb: AuthenticatorCallbacks) {
    val rows = ui.accounts
    // AppNotice has no host at the app's root, so this screen draws its own ("Code copied").
    Scaffold(snackbarHost = { AppNoticeHost() }, topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.auth_title)) },
            navigationIcon = {
                IconButton(onClick = cb.onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.auth_back)) }
            },
            actions = {
                if (rows != null) {
                    IconButton(onClick = cb.onAdd, enabled = !ui.busy) { Icon(Icons.Rounded.Add, stringResource(R.string.auth_add_account)) }
                    IconButton(onClick = cb.onLock) { Icon(Icons.Rounded.Lock, stringResource(R.string.auth_lock)) }
                }
            },
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ui.error?.let { ErrorBanner(it) }
            when {
                !ui.connected -> StateMessage(
                    Icons.Rounded.LinkOff,
                    stringResource(R.string.auth_offline_title),
                    stringResource(R.string.auth_offline_line),
                )
                rows == null && ui.busy -> Unlocking(ui.pendingSetupCode)
                rows == null -> StateMessage(
                    Icons.Rounded.Lock,
                    stringResource(R.string.auth_locked_title),
                    stringResource(R.string.auth_locked_line),
                    action = { PrimaryAction(Icons.Rounded.Fingerprint, stringResource(R.string.auth_unlock), onClick = cb.onUnlock) },
                )
                rows.isEmpty() -> StateMessage(
                    Icons.Rounded.Key,
                    stringResource(R.string.auth_empty_title),
                    stringResource(R.string.auth_empty_line),
                    action = { PrimaryAction(Icons.Rounded.Add, stringResource(R.string.auth_add_account), !ui.busy, cb.onAdd) },
                )
                else -> AccountList(rows, ui, cb)
            }
        }
    }
}

@Composable
private fun ColumnScope.AccountList(rows: List<AuthenticatorAccount>, ui: AuthenticatorUi, cb: AuthenticatorCallbacks) {
    AppTextField(
        ui.query, cb.onQuery, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.auth_search)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
    )
    val needle = ui.query.trim()
    val matches = rows.filter { row -> listOf(row.name, row.issuer, row.account).any { it.contains(needle, true) } }
    if (matches.isEmpty()) {
        StateMessage(
            Icons.Rounded.SearchOff,
            stringResource(R.string.auth_no_match_title),
            stringResource(R.string.auth_no_match_line),
        )
    } else {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(matches, key = { it.ref }) { account ->
                AccountCard(account, ui.now, enabled = !ui.busy, onCopy = { cb.onCopy(account) }, onActions = { cb.onActions(account) })
            }
        }
    }
}

@Composable
private fun ErrorBanner(text: String) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium, color = cs.surfaceContainerLow, contentColor = cs.error,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A whole-screen state: icon tile, headline, one calm line, and the main action at the thumb. */
@Composable
private fun ColumnScope.StateMessage(icon: ImageVector, title: String, line: String, action: (@Composable () -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(44.dp), tint = cs.onPrimaryContainer)
        }
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(line, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (action != null) Box(Modifier.padding(bottom = 16.dp)) { action() }
}

@Composable
private fun PrimaryAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp), shapes = ButtonDefaults.shapes()) {
        Icon(icon, null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/** Waiting for the fingerprint, or for the setup code to be approved on another device. */
@Composable
private fun ColumnScope.Unlocking(setupCode: String?) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoadingIndicator(Modifier.size(72.dp))
        Text(
            stringResource(if (setupCode == null) R.string.auth_waiting else R.string.auth_setup_title),
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
        )
        if (setupCode != null) {
            Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Text(
                    groupedCode(setupCode),
                    style = MaterialTheme.typography.displayMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                    color = cs.primary, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 16.dp, vertical = 28.dp),
                )
            }
            Text(stringResource(R.string.auth_setup_line), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AccountCard(account: AuthenticatorAccount, now: Long, enabled: Boolean, onCopy: () -> Unit, onActions: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val period = account.period.coerceAtLeast(1)
    val remaining = ((account.expiresAt - now + 999L) / 1_000L).coerceIn(0L, period.toLong()).toInt()
    val locked = account.code.isEmpty()
    val expired = !locked && remaining == 0
    Surface(color = cs.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().combinedClickable(
                enabled = enabled && !expired,
                onClickLabel = stringResource(R.string.auth_copy_code),
                onLongClickLabel = stringResource(R.string.auth_account_actions),
                onClick = onCopy, onLongClick = onActions,
            ).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                    Text(account.issuer.ifBlank { account.name }.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = cs.onPrimaryContainer)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(account.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (account.account.isNotBlank() && !account.name.endsWith(account.account)) {
                        Text(account.account, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = onActions, enabled = enabled) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.auth_account_actions)) }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    locked -> Surface(shape = CircleShape, color = cs.secondaryContainer, contentColor = cs.onSecondaryContainer) {
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Lock, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.auth_unlock_code), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    expired -> Text(stringResource(R.string.auth_refreshing), style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
                    else -> {
                        Text(
                            groupedCode(account.code),
                            style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                            color = cs.primary, maxLines = 1, modifier = Modifier.weight(1f),
                        )
                        val left = stringResource(R.string.auth_seconds_left, remaining)
                        Box(Modifier.size(48.dp).clearAndSetSemantics { contentDescription = left }, contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                progress = { remaining.toFloat() / period }, modifier = Modifier.fillMaxSize(),
                                strokeWidth = 4.dp, trackColor = cs.surfaceContainerHighest,
                            )
                            Text(remaining.toString(), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

/** The slide-up sheets: add, scan, paste, rename, actions and remove. */
@Composable
internal fun AuthenticatorSheets(
    sheet: String,
    account: AuthenticatorAccount?,
    value: String,
    cb: AuthenticatorCallbacks,
    onValue: (String) -> Unit,
    onCameraPermissionNeeded: () -> Unit,
    onScanResult: (String) -> Unit,
) {
    val eyebrow = stringResource(R.string.auth_title)
    when (sheet) {
        "add" -> {
            val context = LocalContext.current
            AppSheet(
                icon = Icons.Rounded.Add, eyebrow = eyebrow, title = stringResource(R.string.auth_add_account),
                onDismiss = cb.onDismissSheet,
                primary = stringResource(R.string.auth_scan_qr), primaryEnabled = true,
                onPrimary = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cb.onStartScan()
                    else onCameraPermissionNeeded()
                },
                secondary = {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(onClick = cb.onPasteLink, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.ContentPaste, null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.auth_paste_link), style = MaterialTheme.typography.titleMedium)
                    }
                },
            ) {
                Text(stringResource(R.string.auth_add_line), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        "scan" -> ScanSheet(cb.onDismissSheet, onScanResult)
        "paste", "rename" -> {
            val rename = sheet == "rename"
            AppSheet(
                icon = if (rename) Icons.Rounded.Edit else Icons.Rounded.Link,
                eyebrow = eyebrow,
                title = stringResource(if (rename) R.string.auth_rename_title else R.string.auth_paste_title),
                onDismiss = cb.onDismissSheet,
                primary = stringResource(if (rename) R.string.auth_save_name else R.string.auth_add_account),
                primaryEnabled = value.isNotBlank(),
                onPrimary = {
                    val input = value.trim()
                    if (!rename) cb.onAddUri(input) else account?.let { cb.onRenameValue(it, input) }
                },
            ) {
                AppTextField(
                    value, onValue, Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (rename) KeyboardType.Text else KeyboardType.Password),
                    visualTransformation = if (rename) VisualTransformation.None else PasswordVisualTransformation(),
                    label = { Text(stringResource(if (rename) R.string.auth_name_label else R.string.auth_link_label)) },
                )
            }
        }
        "actions" -> if (account != null) AgentSheet(cb.onDismissSheet) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetHead(Icons.Rounded.Key, eyebrow, account.name)
                Spacer(Modifier.height(12.dp))
                ActionRow(Icons.Rounded.Edit, stringResource(R.string.auth_rename)) { cb.onRename(account) }
                ActionRow(Icons.Rounded.Delete, stringResource(R.string.auth_remove), danger = true) { cb.onAskRemove(account) }
            }
        }
        "remove" -> if (account != null) ConfirmSheet(
            icon = Icons.Rounded.Delete, eyebrow = eyebrow,
            title = stringResource(R.string.auth_remove_title),
            line = stringResource(R.string.auth_remove_line, account.name),
            confirm = stringResource(R.string.auth_remove),
            onConfirm = { cb.onRemove(account) },
            onDismiss = cb.onDismissSheet,
            cancel = stringResource(R.string.auth_cancel),
            destructive = true,
        )
    }
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh,
        contentColor = if (danger) cs.error else cs.onSurface, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null)
            Spacer(Modifier.width(16.dp))
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ScanSheet(onDismiss: () -> Unit, onScanResult: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var torch by remember { mutableStateOf(false) }
    AgentSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth()) {
                SheetHead(Icons.Rounded.QrCodeScanner, stringResource(R.string.auth_title), stringResource(R.string.auth_scan_title), stringResource(R.string.auth_scan_line))
            }
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.extraLarge).background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                // Screenshot tests have no camera: they get the empty frame.
                if (LocalSheetPreview.current) Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(72.dp), tint = cs.onSurfaceVariant)
                else QrScanner(Modifier.fillMaxSize(), torch = torch, onText = onScanResult)
            }
            FilledTonalIconButton(onClick = { torch = !torch }, modifier = Modifier.size(56.dp)) {
                Icon(
                    if (torch) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    stringResource(if (torch) R.string.auth_torch_off else R.string.auth_torch_on),
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.auth_cancel)) }
        }
    }
}
