package com.past9.phoneaos.ui

import android.Manifest
import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.past9.phoneaos.R
import com.past9.phoneaos.remote.QrScanner
import com.past9.phoneaos.ui.theme.Media
import com.past9.phoneaos.ui.theme.Radius
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Screenshot tests only: draw the viewfinder without CameraX, optionally with a problem card showing. */
internal data class ScanPreview(val problem: ScanVerdict.Problem? = null)
internal val LocalScanPreview = staticCompositionLocalOf<ScanPreview?> { null }

/** What became of a scanned code. [Problem] keeps the scanner open with a friendly card. */
internal sealed interface ScanVerdict {
    data object Done : ScanVerdict
    data class Problem(val icon: ImageVector, val title: String, val line: String) : ScanVerdict
}

/**
 * The Authenticator's scanner (0.15.130): the camera fills the screen behind a dimmed scrim with a rounded window cut
 * out of it. Springy corner brackets breathe around the window and a soft sweep passes through it; when a 2FA code is
 * read the brackets join into a full outline in the accent, a check pops, the phone ticks, and it closes. Anything that
 * is not a 2FA code shakes the frame and says why, and scanning carries on.
 */
@Composable
internal fun AuthScanner(reduce: Boolean, onClose: () -> Unit, onManual: () -> Unit, onText: suspend (String) -> ScanVerdict) {
    val context = LocalContext.current
    val activity = remember(context) { generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull() }
    val preview = LocalScanPreview.current
    var granted by remember { mutableStateOf(preview != null || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        refused = !ok && activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    }
    Box(Modifier.fillMaxSize().background(Media.stage)) {
        if (granted) ScannerLive(reduce, onClose, onManual, onText)
        else CameraAsk(reduce, refused, onAllow = {
            if (refused) runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
            else ask.launch(Manifest.permission.CAMERA)
        }, onClose = onClose, onManual = onManual)
    }
}

@Composable
private fun ScannerLive(reduce: Boolean, onClose: () -> Unit, onManual: () -> Unit, onText: suspend (String) -> ScanVerdict) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var torch by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf(false) }
    val preview = LocalScanPreview.current
    var problem by remember { mutableStateOf(preview?.problem) }
    var last by remember { mutableStateOf("" to 0L) }
    val shake = remember { Animatable(0f) }
    val latestOnText by rememberUpdatedState(onText)
    val latestClose by rememberUpdatedState(onClose)

    fun read(text: String) {
        val now = System.currentTimeMillis()
        if (busy || success || (text == last.first && now - last.second < 3_000)) return
        last = text to now
        busy = true
        scope.launch {
            when (val v = latestOnText(text)) {
                ScanVerdict.Done -> {
                    success = true; problem = null
                    view.confirmHaptic()
                    delay(if (reduce) 300 else 850)
                    latestClose()
                }
                is ScanVerdict.Problem -> {
                    problem = v
                    view.rejectHaptic()
                    if (!reduce) for (x in listOf(14f, -12f, 8f, -4f, 0f)) shake.animateTo(x, tween(55))
                }
            }
            busy = false
        }
    }
    LaunchedEffect(problem) { if (problem != null && preview == null) { delay(3_800); problem = null } }

    if (preview == null) QrScanner(Modifier.fillMaxSize(), torch = torch) { read(it) }

    val successP by animateFloatAsState(if (success) 1f else 0f, if (reduce) tween(0) else spring(dampingRatio = 0.55f, stiffness = 380f), label = "success")
    val breathe = if (reduce || success) 0f else rememberInfiniteTransition(label = "breathe")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b").value
    val sweep = if (reduce || success) -1f else rememberInfiniteTransition(label = "sweep")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "s").value
    val accent = cs.primary
    val bracket = lerp(Media.onStage, accent, successP)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = (minOf(maxWidth, maxHeight) * 0.72f).coerceAtMost(320.dp)
        val top = maxHeight * 0.42f - side / 2
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            val s = side.toPx(); val l = (size.width - s) / 2; val t = top.toPx()
            val r = Radius.xl.toPx()
            drawRect(Media.scanScrim)
            drawRoundRect(Media.stage, Offset(l, t), Size(s, s), CornerRadius(r), blendMode = BlendMode.Clear)
            if (successP > 0f) drawRoundRect(accent.copy(alpha = 0.22f * successP.coerceIn(0f, 1f)), Offset(l, t), Size(s, s), CornerRadius(r))
            if (sweep >= 0f) {
                val window = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(l, t, l + s, t + s), CornerRadius(r))) }
                clipPath(window) {
                    val y = t + s * sweep
                    val band = 72.dp.toPx()
                    drawRect(Brush.verticalGradient(listOf(accent.copy(alpha = 0f), accent.copy(alpha = 0.30f)), y - band, y), Offset(l, y - band), Size(s, band))
                    drawLine(accent, Offset(l + 20.dp.toPx(), y), Offset(l + s - 20.dp.toPx(), y), 3.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        // The brackets: their arms grow until they meet when a code is read.
        Canvas(Modifier.fillMaxSize().graphicsLayer {
            translationX = shake.value * density
            val k = 1f + 0.025f * breathe + 0.04f * (successP - successP * successP).coerceAtLeast(0f) * 4f
            scaleX = k; scaleY = k
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, (top + side / 2) / maxHeight)
        }) {
            val s = side.toPx(); val l = (size.width - s) / 2; val t = top.toPx(); val rr = Radius.xl.toPx()
            val rgt = l + s; val b = t + s
            val arm = rr + (s * 0.16f) + (s / 2 - rr - s * 0.16f) * successP.coerceIn(0f, 1f)
            val p = Path().apply {
                moveTo(l, t + arm); lineTo(l, t + rr); arcTo(Rect(l, t, l + 2 * rr, t + 2 * rr), 180f, 90f, false); lineTo(l + arm, t)
                moveTo(rgt - arm, t); lineTo(rgt - rr, t); arcTo(Rect(rgt - 2 * rr, t, rgt, t + 2 * rr), 270f, 90f, false); lineTo(rgt, t + arm)
                moveTo(rgt, b - arm); lineTo(rgt, b - rr); arcTo(Rect(rgt - 2 * rr, b - 2 * rr, rgt, b), 0f, 90f, false); lineTo(rgt - arm, b)
                moveTo(l + arm, b); lineTo(l + rr, b); arcTo(Rect(l, b - 2 * rr, l + 2 * rr, b), 90f, 90f, false); lineTo(l, b - arm)
            }
            drawPath(p, bracket, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
        }
        AnimatedVisibility(success, Modifier.align(Alignment.TopCenter).padding(top = top + side / 2 - 48.dp),
            enter = scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f)) + fadeIn()) {
            Box(Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = cs.onPrimary, modifier = Modifier.size(48.dp))
            }
        }
        // Title above the window.
        Column(Modifier.align(Alignment.TopCenter).padding(top = (top - 132.dp).coerceAtLeast(80.dp)).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.auth_scan_title), style = MaterialTheme.typography.headlineSmall, color = Media.onStage, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.auth_scan_sub), style = MaterialTheme.typography.bodyMedium, color = Media.onStage.copy(alpha = 0.72f), textAlign = TextAlign.Center)
        }
        // Hint under the window.
        Text(stringResource(R.string.auth_scan_hint), style = MaterialTheme.typography.labelLarge, color = Media.onStage.copy(alpha = 0.85f),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = top + side + 20.dp))
    }

    // Top controls.
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassButton(Icons.Rounded.Close, stringResource(R.string.auth_close), false, onClose)
        Spacer(Modifier.weight(1f))
        GlassButton(if (torch) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
            stringResource(if (torch) R.string.auth_torch_off else R.string.auth_torch_on), torch) { torch = !torch }
    }

    // Bottom: the friendly error card, and the way out to typing the key.
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 20.dp), verticalArrangement = Arrangement.Bottom,
        horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(problem != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            val p = problem
            if (p != null) Surface(color = cs.errorContainer, contentColor = cs.onErrorContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(MaterialShapes.Cookie7Sided.toShape()).background(cs.error), contentAlignment = Alignment.Center) {
                        Icon(p.icon, null, tint = cs.onError, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.titleSmall)
                        Text(p.line, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Surface(onClick = onManual, shape = RoundedCornerShape(50), color = Media.glassStrong, contentColor = Media.onGlass, modifier = Modifier.heightIn(min = 52.dp)) {
            Row(Modifier.padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Keyboard, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.auth_enter_key_instead), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun GlassButton(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = if (on) cs.primary else Media.glassStrong, contentColor = if (on) cs.onPrimary else Media.onGlass,
        modifier = Modifier.size(52.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label) }
    }
}

/** Before the camera: why it is needed, in the app's own shapes, not a bare system prompt. */
@Composable
private fun CameraAsk(reduce: Boolean, refused: Boolean, onAllow: () -> Unit, onClose: () -> Unit, onManual: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val turn = if (reduce) 0f else rememberInfiniteTransition(label = "cam").animateFloat(0f, 360f, infiniteRepeatable(tween(40_000, easing = LinearEasing)), label = "t").value
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth()) { GlassButton(Icons.Rounded.Close, stringResource(R.string.auth_close), false, onClose) }
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(196.dp).graphicsLayer { rotationZ = turn }.clip(MaterialShapes.SoftBurst.toShape()).background(cs.primaryContainer))
            Box(Modifier.size(104.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.QrCodeScanner, null, tint = cs.onPrimary, modifier = Modifier.size(48.dp))
            }
        }
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.auth_cam_title), style = MaterialTheme.typography.headlineMedium, color = Media.onStage, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(if (refused) R.string.auth_cam_denied else R.string.auth_cam_body), style = MaterialTheme.typography.bodyLarge,
            color = Media.onStage.copy(alpha = 0.75f), textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1f))
        Button(onClick = onAllow, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes()) {
            Icon(if (refused) Icons.Rounded.Settings else Icons.Rounded.CameraAlt, null); Spacer(Modifier.width(10.dp))
            Text(stringResource(if (refused) R.string.auth_cam_settings else R.string.auth_cam_allow), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onManual, modifier = Modifier.heightIn(min = 52.dp)) {
            Text(stringResource(R.string.auth_enter_key_instead), style = MaterialTheme.typography.titleSmall, color = Media.onStage)
        }
    }
}
