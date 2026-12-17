package com.past9.phoneaos.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow

/** Draws a [Morph] at a given progress, scaled to the layout bounds. */
class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress)
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

fun RoundedPolygon.unit(): RoundedPolygon = normalized()

/** A mascot: its resting shape, the shape it breathes into while working, and whether it may spin. */
data class Mascot(val id: String, val label: String, val rest: RoundedPolygon, val busy: RoundedPolygon, val spins: Boolean)

val Mascots = listOf(
    Mascot("scout", "Scout", MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst, true),
    Mascot("ghost", "Ghost", MaterialShapes.Ghostish, MaterialShapes.Ghostish, false),
    Mascot("clover", "Clover", MaterialShapes.Clover4Leaf, MaterialShapes.Clover8Leaf, true),
    Mascot("bloom", "Bloom", MaterialShapes.Flower, MaterialShapes.Sunny, true),
    Mascot("puff", "Puff", MaterialShapes.Puffy, MaterialShapes.Cookie12Sided, false),
    Mascot("gem", "Gem", MaterialShapes.Gem, MaterialShapes.PuffyDiamond, false),
    Mascot("pebble", "Pebble", MaterialShapes.Pill, MaterialShapes.Oval, false),
    Mascot("heart", "Heart", MaterialShapes.Heart, MaterialShapes.Heart, false),
    Mascot("bun", "Bun", MaterialShapes.Bun, MaterialShapes.Arch, false),
)

fun mascotOf(id: String) = Mascots.firstOrNull { it.id == id } ?: Mascots.first()

/**
 * THE MASCOT SLOT. The user's chosen shape with a face. At rest it sits still; while the agent
 * works it breathes into its busy shape (and turns, if the shape is radially symmetric; a
 * spinning ghost or heart would look broken, so those bob instead). The customizable
 * character drops in here later without touching any screen.
 */
@Composable
fun AgentAvatar(working: Boolean, modifier: Modifier = Modifier, size: Dp = 40.dp, needsYou: Boolean = false, mascot: String? = null, color: Color? = null) {
    val m = mascotOf(mascot ?: com.past9.phoneaos.ui.theme.LocalMascot.current)
    val morph = remember(m) { Morph(m.rest.unit(), m.busy.unit()) }
    val amount by animateFloatAsState(if (working) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 380f), label = "work")
    // Battery: the endless spin/breathe only exists while the agent works (or is settling back to rest).
    // Idle avatars used to redraw every frame on every screen.
    val animating = working || amount > 0.001f
    val (spin, breathe) = if (animating) {
        val t = rememberInfiniteTransition(label = "avatar")
        val sp by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin")
        val br by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "breathe")
        sp to br
    } else 0f to 0f
    val fill = color ?: if (needsYou) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val eye = if (needsYou && color == null) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    if (m.spins) rotationZ = spin * amount else translationY = -size.toPx() * 0.05f * breathe * amount
                    val s = 1f + 0.04f * breathe * amount; scaleX = s; scaleY = s
                }
                .clip(MorphShape(morph, (0.15f + 0.85f * breathe) * amount))
                .background(fill)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(size * 0.14f), modifier = Modifier.graphicsLayer { if (!m.spins) translationY = -size.toPx() * 0.05f * breathe * amount }) {
            repeat(2) { Box(Modifier.size(size * 0.09f, size * 0.15f).clip(RoundedCornerShape(50)).background(eye)) }
        }
    }
}

/** Subtle Material 3 Expressive spring press feedback for tappable cards. */
fun Modifier.pressable(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press-scale")
    graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(enabled = enabled, interactionSource = source, indication = ripple(), role = Role.Button, onClick = onClick)
}

/** Eyebrow + one line saying what the section is for. */
@Composable
fun SectionHeader(eyebrow: String, line: String? = null, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(eyebrow.uppercase(), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
            if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

/**
 * Collapsible section header for compact Android screens: one tappable header row with eyebrow,
 * optional summary count/subtitle, optional "See all" action, and a spring-rotated chevron.
 */
@Composable
fun CollapsibleSectionHeader(
    eyebrow: String,
    summary: String? = null,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "section-fold")
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(onClick = onToggle, shape = MaterialTheme.shapes.small, color = Color.Transparent, modifier = Modifier.weight(1f)) {
            Row(Modifier.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(eyebrow.uppercase(), style = Eyebrow, color = cs.primary)
                    if (!summary.isNullOrBlank()) {
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.ExpandMore, if (expanded) "Collapse $eyebrow" else "Expand $eyebrow", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = turn })
            }
        }
        trailing()
    }
}

/** Animated collapsible body paired with [CollapsibleSectionHeader]. */
@Composable
fun CollapsibleBody(expanded: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(),
        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(),
    ) { content() }
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape: Shape = MaterialTheme.shapes.large,
    padding: PaddingValues = PaddingValues(18.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(onClick = onClick ?: {}, modifier = modifier.fillMaxWidth(), enabled = onClick != null, shape = shape, color = container) {
        Column(Modifier.padding(padding), content = content)
    }
}

/** Press-to-squish: the container morphs and springs back. */
@Composable
fun MorphIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 48.dp, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    rest: RoundedPolygon = MaterialShapes.Circle, pressed: RoundedPolygon = MaterialShapes.Cookie6Sided, enabled: Boolean = true, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val morph = remember(rest, pressed) { Morph(rest.unit(), pressed.unit()) }
    val p by animateFloatAsState(if (isPressed) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 800f), label = "press")
    Box(
        modifier.size(size).graphicsLayer { val s = 1f - p * 0.06f; scaleX = s; scaleY = s }
            .clip(MorphShape(morph, p)).background(container)
            .clickable(enabled = enabled, interactionSource = source, indication = androidx.compose.material3.ripple(), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * Bottom padding a list needs so its last row clears the floating bar. [barHeight] is the bar as measured, with the
 * system navigation inset and its own bottom margin inside it; [navInset] is that inset. The result is counted from the
 * top of the inset, so a page that draws to the screen edge adds the inset on top. Never less than the old fixed 112dp.
 */
fun barClearance(barHeight: androidx.compose.ui.unit.Dp, navInset: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    maxOf(112.dp, barHeight - navInset + 16.dp)

/** Secondary screens: a large flexible top bar that collapses as you scroll, and a back arrow. */
@Composable
fun SubScreen(title: String, subtitle: String?, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, fab: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            val wide = com.past9.phoneaos.ui.widthClass() != com.past9.phoneaos.ui.WidthClass.COMPACT
            LargeFlexibleTopAppBar(
                modifier = Modifier.padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp) - 16.dp),
                title = { Text(title) },
                subtitle = subtitle?.let { { Text(it) } },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.ui_back)) } },
                actions = actions,
                scrollBehavior = scroll,
                // On a wide screen the bar is inset to the content column, so it keeps one colour: a tinted band in the middle would read as a frame.
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = if (wide) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        // The button sits at the content column's edge, not the far edge of a tablet.
        floatingActionButton = { Box(Modifier.padding(end = com.past9.phoneaos.ui.sidePad(16.dp) - 16.dp)) { fab() } },
        // Edge to edge: the window is not resized for the keyboard, so the page makes room for it here, once, for every
        // secondary screen. The navigation bar inset is already in the padding the page gets, so it is not counted twice.
        content = { pad -> Box(Modifier.fillMaxSize().consumeWindowInsets(PaddingValues(bottom = pad.calculateBottomPadding())).imePadding()) { content(pad) } },
    )
}

@Composable
fun EmptyState(title: String, line: String, modifier: Modifier = Modifier, shape: RoundedPolygon = MaterialShapes.Clover4Leaf) {
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val s = remember(shape) { Morph(shape.unit(), shape.unit()) }
        Box(Modifier.size(88.dp).clip(MorphShape(s, 0f)).background(MaterialTheme.colorScheme.secondaryContainer))
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun StatusPill(text: String, container: Color, content: Color, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(50), color = container) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = content)
    }
}

fun relativeTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val d = (now - ms) / 1000
    return when {
        d < 60 -> "just now"; d < 3600 -> "${d / 60} min ago"; d < 86400 -> "${d / 3600} h ago"
        d < 7 * 86400 -> "${d / 86400} d ago"
        else -> java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
    }
}

@Composable
fun relativeTimeL(ms: Long, now: Long = System.currentTimeMillis()): String {
    val d = (now - ms) / 1000
    return when {
        d < 60 -> stringResource(R.string.ui_just_now); d < 3600 -> stringResource(R.string.ui_min_ago, d / 60); d < 86400 -> stringResource(R.string.ui_h_ago, d / 3600)
        d < 7 * 86400 -> stringResource(R.string.ui_d_ago, d / 86400)
        else -> java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
    }
}
