package com.past9.phoneaos.ui

import android.Manifest
import android.app.Activity
import android.content.ContextWrapper
import android.view.WindowManager
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.past9.phoneaos.remote.QrScanner
import com.past9.phoneaos.remote.RemoteSession
import com.past9.phoneaos.vaultgate.VaultGateKey
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private data class AuthenticatorAccount(
    val ref: String, val name: String, val issuer: String, val account: String,
    val code: String, val period: Int, val expiresAt: Long,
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

@OptIn(ExperimentalMaterial3Api::class)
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

    fun unlock() = run("Couldn’t unlock Authenticator. Check the linked device and try again.") {
        accounts = it.unlock()
    }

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
        run("Couldn’t add that account. Check the setup link and try again.") {
            it.add(uri.trim())
            accounts = it.refresh()
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) sheet = "scan" else error = "Allow camera access to scan, or paste the setup link."
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Authenticator") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            actions = {
                if (accounts != null) {
                    IconButton(onClick = { sheet = "add" }, enabled = !busy) { Icon(Icons.Rounded.Add, "Add account") }
                    IconButton(onClick = { lock() }) { Icon(Icons.Rounded.Lock, "Lock Authenticator") }
                }
            },
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            val rows = accounts
            when {
                remote == null -> Text("Connect to your linked computer to use Authenticator.")
                rows == null -> {
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        val setupCode = client?.pendingSetupCode
                        if (setupCode == null) {
                            Text("Waiting for biometric confirmation.")
                        } else {
                            Text("Approve setup on another linked device and check that the code matches.")
                            Text(setupCode, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        Button(onClick = ::unlock) { Text("Unlock Authenticator") }
                    }
                }
                rows.isEmpty() -> {
                    Text("Add your first account", style = MaterialTheme.typography.headlineSmall)
                    Text("Microsoft Authenticator can't export. For each site, open its security settings, choose set up authenticator again, and scan the QR here (and in Microsoft Authenticator if you want both).")
                    FilledTonalButton(onClick = { sheet = "add" }, enabled = !busy) { Text("Add account") }
                }
                else -> {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Search accounts") }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
                    val matches = rows.filter { listOf(it.name, it.issuer, it.account).any { value -> value.contains(query.trim(), true) } }
                    if (matches.isEmpty()) Text("No matching accounts.")
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(matches, key = { it.ref }) { account ->
                            AuthenticatorRow(account, now, enabled = !busy, onActions = {
                                selected = account
                                sheet = "actions"
                            }, onCopy = {
                                run("Couldn’t copy the code. Unlock and try again.") {
                                    val code = if (account.code.isEmpty()) it.copyLocked(account) else account.code
                                    if (code.isNotEmpty()) {
                                        context.copyField(code)
                                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            })
                        }
                    }
                }
            }
        }
    }

    if (sheet.isNotEmpty()) AgentSheet(onDismiss = { sheet = ""; value = "" }, securePolicy = SecureFlagPolicy.SecureOn) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (sheet) {
                "add" -> {
                    Text("Add account", style = MaterialTheme.typography.headlineSmall)
                    OutlinedButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) sheet = "scan"
                        else camera.launch(Manifest.permission.CAMERA)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Scan QR") }
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        val copied = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.trim()
                        value = copied?.takeIf { it.startsWith("otpauth://") || it.startsWith("otpauth-migration://") }
                            ?.toString().orEmpty()
                        sheet = "paste"
                    }, modifier = Modifier.fillMaxWidth()) { Text("Paste link") }
                }
                "scan" -> {
                    Text("Scan a setup QR code", style = MaterialTheme.typography.headlineSmall)
                    QrScanner(Modifier.fillMaxWidth().aspectRatio(1f)) { uri ->
                        if (sheet == "scan" && (uri.startsWith("otpauth://") || uri.startsWith("otpauth-migration://"))) add(uri)
                    }
                }
                "paste", "rename" -> {
                    val rename = sheet == "rename"
                    Text(if (rename) "Rename account" else "Paste setup link", style = MaterialTheme.typography.headlineSmall)
                    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = if (rename) KeyboardType.Text else KeyboardType.Password),
                        visualTransformation = if (rename) VisualTransformation.None else PasswordVisualTransformation(),
                        label = { Text(if (rename) "Account name" else "Setup link") })
                    Button(enabled = value.isNotBlank(), onClick = {
                        val input = value.trim()
                        if (!rename) add(input)
                        else selected?.let { account ->
                            sheet = ""
                            value = ""
                            run("Couldn’t rename the account.") { it.account("rename", account, input); accounts = it.refresh() }
                        }
                    }) { Text(if (rename) "Save name" else "Add account") }
                }
                "actions" -> selected?.let { account ->
                    Text(account.name, style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = { value = account.name; sheet = "rename" }) { Text("Rename") }
                    TextButton(onClick = { sheet = "remove" }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                }
                "remove" -> selected?.let { account ->
                    Text("Remove account?", style = MaterialTheme.typography.headlineSmall)
                    Text("Remove the Authenticator code for ${account.name}.")
                    Button(onClick = {
                        sheet = ""
                        run("Couldn’t remove the account.") { it.account("remove", account); accounts = it.refresh() }
                    }) { Text("Confirm removal") }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AuthenticatorRow(account: AuthenticatorAccount, now: Long, enabled: Boolean, onActions: () -> Unit, onCopy: () -> Unit) {
    val remaining = ((account.expiresAt - now + 999L) / 1_000L).coerceIn(0L, account.period.toLong())
    val locked = account.code.isEmpty()
    val expired = !locked && remaining == 0L
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Row(Modifier.fillMaxWidth().combinedClickable(enabled = enabled && !expired, onClickLabel = "Copy code",
            onLongClickLabel = "Account actions", onClick = onCopy, onLongClick = onActions).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    Text((account.issuer.ifBlank { account.name }).take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(account.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (account.account.isNotBlank() && !account.name.endsWith(account.account)) {
                    Text(account.account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (locked) Text("Unlock code", style = MaterialTheme.typography.labelLarge)
                else Text(if (expired) "Refreshing…" else account.code.chunked(account.code.length / 2).joinToString(" "),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary)
            }
            if (locked) Icon(Icons.Rounded.Lock, "Biometric lock")
            else Box(Modifier.size(36.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { remaining.toFloat() / account.period }, modifier = Modifier.fillMaxSize(), strokeWidth = 3.dp)
                Text(remaining.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
