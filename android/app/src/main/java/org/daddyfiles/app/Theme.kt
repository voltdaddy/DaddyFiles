package org.daddyfiles.app

import androidx.compose.animation.AnimatedVisibility
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class Colours(
    val body: Color, val card: Color, val text: Color, val dim: Color, val line: Color, val green: Color, val onGreen: Color,
    val bar: Color, val tab: Color, val tabInk: Color, val soft: Color, val softInk: Color, val bad: Color, val dark: Boolean,
)

private val Day = Colours(
    Color(0xFFF3F7F4), Color(0xFFFFFFFF), Color(0xFF16211B), Color(0xFF55635B), Color(0xFFDCE5DF), Color(0xFF1B7A43), Color(0xFFFFFFFF),
    Color(0xFF1B7A43), Color(0xFFFFFFFF), Color(0xFF1B7A43), Color(0xFFDCF0E3), Color(0xFF0F5730), Color(0xFFB3261E), false,
)
private val Night = Colours(
    Color(0xFF101713), Color(0xFF1B241F), Color(0xFFE8EFEA), Color(0xFFA2B0A7), Color(0xFF2D3932), Color(0xFF5CCB8A), Color(0xFF06281A),
    Color(0xFF17462C), Color(0xFFA9E8C2), Color(0xFF0B3520), Color(0xFF234333), Color(0xFFB4EBCA), Color(0xFFFFB4AB), true,
)

val LocalColours = staticCompositionLocalOf { Day }
val c: Colours @Composable get() = LocalColours.current

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val p = if (dark) Night else Day
    val base = if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        base.copy(
            primary = p.green, onPrimary = p.onGreen, background = p.body, onBackground = p.text, surface = p.card, onSurface = p.text, onSurfaceVariant = p.dim,
            surfaceContainer = p.card, surfaceContainerLow = p.card, surfaceContainerHigh = p.card, outline = p.line, secondaryContainer = p.soft, onSecondaryContainer = p.softInk,
        ),
    ) {
        CompositionLocalProvider(LocalColours provides p, LocalTextSelectionColors provides TextSelectionColors(p.green, p.green.copy(alpha = 0.3f)), content = content)
    }
}

// ---- Icons: lines only, all drawn on 24 by 24 ----------------------------

private fun icon(path: String, width: Float = 1.9f) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

object Icons {
    val Open = icon("M13 4h7v7M20 4l-9 9M17 14v6H4V7h6", 2f)
    val Share = icon("M8.300 10.900l7.400-4.300M8.300 13.100l7.400 4.300M6 9.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5zM18 3a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5zM18 16a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5z")
    val Info = icon("M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 11v5M12 8h.01", 2f)
    val Trash = icon("M4 7h16M9 7V4h6v3M6.500 7l1 13h9l1-13M10 11v5M14 11v5")
    val Menu = icon("M4 7h16M4 12h11M4 17h16", 2f)
    val Back = icon("M20 12H5M11 5l-7 7 7 7", 2f)
    val Next = icon("M9 5l7 7-7 7", 2.4f)
    val Play = icon("M8 5.500l10 6.500-10 6.500z", 2.4f)
    val Pause = icon("M9 6v12M15 6v12", 3f)
    val Close = icon("M6 6l12 12M18 6L6 18", 2.1f)
    val Search = icon("M10.5 4a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13zM15.5 15.5L20 20", 2f)
    val Check = icon("M5 12.5l4.700 4.700L19 7", 3.2f)
    val Up = icon("M12 20V4M5 11l7-7 7 7", 2.2f)
    val Down = icon("M12 4v16M5 13l7 7 7-7", 2.2f)
    val Send = icon("M12 16V5M7 9.500l5-5 5 5M5 20h14", 2.4f)
    val Receive = icon("M12 4v11M7 10.500l5 5 5-5M5 20h14", 2.4f)
    val Phone = icon("M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2")
    val Scan = icon("M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3M8 8h2.600v2.600H8zM13.400 8H16v2.600h-2.600zM8 13.400h2.600V16H8zM13.400 13.400h.01M16 13.400h.01M13.400 16h.01M16 16h.01", 1.8f)
    val Pc = icon("M3 5h18v11H3zM8 20h8M12 16v4")
    val File = icon("M7 3h7l4 4v14H7zM14 3v4h4")
    val Folder = icon("M3 6h6l2 2h10v11H3z")
    val Swap = icon("M7 4v15M3.500 8L7 4l3.500 4M17 20V5M13.500 16l3.500 4 3.500-4")
    val Clock = icon("M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 8v4.500l3 2")
    val Dials = icon("M4 7h8M18 7h2M15 4.500v5M4 17h2M12 17h8M9 14.500v5")
    val Grid = icon("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val List = icon("M4 5h4v4H4zM4 15h4v4H4zM12 7h8M12 17h8")
    val Compact = icon("M4 5h16M4 9.700h16M4 14.300h16M4 19h16")
    val NoLink = icon("M3 9a13 13 0 0 1 18 0M6.500 13a8 8 0 0 1 11 0M12 18h.01M4 3l16 18", 1.6f)
    val NoSpace = icon("M4 5h16v14H4zM4 14h16M16 17h.01", 1.6f)
    val No = icon("M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM6 6l12 12", 1.6f)
    val Lock = icon("M6 11h12v9H6zM9 11V7a3 3 0 0 1 6 0v4M12 15v2", 1.6f)
    private val categories = mapOf(
        Category.Apps to icon("M5 5h5v5H5zM14 5h5v5h-5zM5 14h5v5H5zM14 14h5v5h-5z"),
        Category.Photos to icon("M4 5h16v14H4zM4 16l5-5 4 4 2-2 5 5M15.500 9h.01"),
        Category.Videos to icon("M4 5h16v14H4zM10 9l5 3-5 3z"),
        Category.Files to icon("M7 3h7l4 4v14H7zM14 3v4h4M10 12h5M10 16h5"),
        Category.Music to icon("M9 17V6l10-2v11M9 17a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0zM19 15a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0z"),
        Category.Contacts to icon("M12 4a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM4.500 20c.5-3.600 3.600-5 7.500-5s7 1.400 7.500 5"),
    )

    operator fun get(c: Category) = categories.getValue(c)
}

@Composable
fun Sign(icon: ImageVector, size: Dp = 24.dp, tint: Color = c.text, name: String? = null, modifier: Modifier = Modifier) = Icon(icon, name, modifier.size(size), tint)

// ---- Movement -------------------------------------------------------------

/** Quick at first, then settling. All movement of the app uses this, and none takes longer than a quarter of a second. */
val Settling = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** One thing in the place of another, without a jump in height. */
fun softly() = ContentTransform(fadeIn(tween(200, 30)), fadeOut(tween(110)), 0f, SizeTransform(clip = false) { _, _ -> tween(240, easing = Settling) })

/** Something that comes and goes, and moves what is below it gently out of the way. */
@Composable
fun Coming(show: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    AnimatedVisibility(show, modifier, expandVertically(tween(240, easing = Settling)) + fadeIn(tween(200)), shrinkVertically(tween(220, easing = Settling)) + fadeOut(tween(120))) { content() }

/** For what really takes a while. What is there within a blink shows no circle, because a flash of one looks like a fault. */
@Composable
fun Waiting(modifier: Modifier = Modifier) {
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        long = true
    }
    AnimatedVisibility(long, modifier, fadeIn(tween(160))) { CircularProgressIndicator(Modifier.size(40.dp).semantics { contentDescription = "Loading" }, c.green, 3.5.dp) }
}

// ---- Text and buttons ----------------------------------------------------

@Composable
fun Say(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = c.text, weight: FontWeight = FontWeight.Normal, lines: Int = Int.MAX_VALUE, align: TextAlign? = null,
    figures: Boolean = false,
) = Text(
    text, modifier, color, fontSize = size, lineHeight = size * 1.35f, fontWeight = weight, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align,
    style = if (figures) TextStyle(fontFeatureSettings = "tnum") else TextStyle.Default,
)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, align: TextAlign? = null) = Say(text, modifier, 13.sp, c.dim, lines = lines, align = align)

@Composable
fun Strong(text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = c.text, lines: Int = Int.MAX_VALUE, align: TextAlign? = null) =
    Say(text, modifier, size, color, FontWeight.SemiBold, lines, align)

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, strong: Boolean = false, enabled: Boolean = true, icon: ImageVector? = null, tall: Dp = 52.dp, onClick: () -> Unit) {
    val ink = if (strong) c.onGreen else c.softInk
    Row(
        modifier.alpha(if (enabled) 1f else 0.5f).clip(CircleShape).background(if (strong) c.green else c.soft).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = tall).padding(horizontal = 16.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Sign(icon, 21.dp, ink)
            Spacer(Modifier.width(8.dp))
        }
        Strong(text, size = 16.sp, color = ink, lines = 1)
    }
}

@Composable
fun RoundButton(icon: ImageVector, name: String, modifier: Modifier = Modifier, tint: Color = c.text, fill: Color = Color.Transparent, onClick: () -> Unit) = Box(
    modifier.clip(CircleShape).background(fill).clickable(role = Role.Button, onClick = onClick).size(44.dp), Alignment.Center,
) { Sign(icon, 22.dp, tint, name) }

/** The mark on something chosen. */
@Composable
fun Tick(on: Boolean, size: Dp = 24.dp, round: Dp = size / 2, modifier: Modifier = Modifier) = Box(
    modifier.size(size).clip(RoundedCornerShape(round)).background(if (on) c.green else Color.Transparent).border(2.dp, if (on) c.green else c.dim, RoundedCornerShape(round)), Alignment.Center,
) { if (on) Sign(Icons.Check, size * 0.62f, c.onGreen) }

@Composable
fun Toggle(on: Boolean, onChange: (Boolean) -> Unit) = Switch(
    on, onChange,
    colors = SwitchDefaults.colors(checkedThumbColor = c.onGreen, checkedTrackColor = c.green, uncheckedThumbColor = c.dim, uncheckedTrackColor = c.line, uncheckedBorderColor = Color.Transparent),
)

@Composable
fun Card(modifier: Modifier = Modifier, pad: Dp = 0.dp, gap: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(pad), Arrangement.spacedBy(gap), content = content)

@Composable
fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))

@Composable
fun Disc(icon: ImageVector, size: Dp = 46.dp, modifier: Modifier = Modifier) = Box(modifier.size(size).clip(CircleShape).background(c.soft), Alignment.Center) { Sign(icon, size * 0.52f, c.softInk) }

/** The green bar at the top. */
@Composable
fun TopBar(title: String, icon: ImageVector, iconName: String, onIcon: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, below: @Composable ColumnScope.() -> Unit = {}) = Column(
    Modifier.fillMaxWidth().background(c.bar).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(icon, iconName, tint = Color.White, onClick = onIcon)
        Say(title, Modifier.weight(1f).padding(start = 6.dp).semantics { heading() }, 21.sp, Color.White, FontWeight.SemiBold, 1)
        actions()
    }
    below()
}

/** For pages without a bar at the bottom: where the phone has its three buttons on the screen, the page ends above them. */
@Composable
fun Modifier.aboveButtons() = windowInsetsPadding(WindowInsets.tappableElement.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))

/** Where the phone only has the thin line, the page runs on below it, and just the last thing keeps clear of it. */
@Composable
fun lineRoom(): Dp = (WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() - WindowInsets.tappableElement.asPaddingValues().calculateBottomPadding()).coerceAtLeast(0.dp)

/** The buttons at the bottom, within reach of the thumb. */
@Composable
fun BottomBar(content: @Composable RowScope.() -> Unit) = Column(Modifier.fillMaxWidth().background(c.card)) {
    Line()
    Row(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = 14.dp, vertical = 10.dp),
        Arrangement.spacedBy(10.dp), content = content,
    )
}
