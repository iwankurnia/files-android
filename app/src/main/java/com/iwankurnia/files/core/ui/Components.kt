package com.iwankurnia.files.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * The shared building blocks. Rules that hold everywhere (from the design canvas and Iwan):
 * - every button is a full pill or a circle, at least 44 dp;
 * - a pill that groups tabs or buttons sits in the true centre of the screen; a lone round button
 *   that goes with it hangs on the edge (use a Box with Alignment.Center / CenterEnd, never a Row);
 * - colours come from MaterialTheme (system dynamic colour), and every container colour is used
 *   with its own "on" colour.
 */

/** Material 3 Expressive "cookie": a circle with [lobes] soft scallops (folders, the vault, the icon). */
class CookieShape(private val lobes: Int = 9, private val depth: Float = 0.08f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = minOf(cx, cy)
        val steps = lobes * 16
        for (i in 0..steps) {
            val t = 2 * PI * i / steps - PI / 2
            val rr = r * (1 - depth * (1 - cos(lobes * (t + PI / 2))) / 2).toFloat()
            val x = cx + rr * cos(t).toFloat()
            val y = cy + rr * sin(t).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

val Cookie9 = CookieShape(9)

/** Round tonal icon button, 44 dp, the app's standard small action. */
@Composable
fun RoundIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
    size: Dp = 44.dp,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(size),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = container, contentColor = content,
            disabledContainerColor = container.copy(alpha = 0.5f), disabledContentColor = content.copy(alpha = 0.4f),
        ),
    ) { Icon(icon, contentDescription = contentDescription) }
}

@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) =
    RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick, modifier)

@Composable
fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier, description: String = "Close") =
    RoundIconButton(Icons.Rounded.Close, description, onClick, modifier)

enum class PillStyle { TONAL, ACCENT, CONTAINER, DANGER }

/**
 * A full pill button. [big] = 56 dp (primary actions at the bottom), else 44 dp.
 * ACCENT = primary/onPrimary, CONTAINER = primaryContainer, DANGER = errorContainer.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.TONAL,
    icon: ImageVector? = null,
    big: Boolean = false,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (style) {
        PillStyle.TONAL -> cs.surfaceContainerHigh to cs.onSurface
        PillStyle.ACCENT -> cs.primary to cs.onPrimary
        PillStyle.CONTAINER -> cs.primaryContainer to cs.onPrimaryContainer
        PillStyle.DANGER -> cs.errorContainer to cs.onErrorContainer
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) bg else bg.copy(alpha = 0.5f),
        contentColor = if (enabled) fg else fg.copy(alpha = 0.5f),
        modifier = modifier.heightIn(min = if (big) 56.dp else 44.dp),
    ) {
        Row(
            Modifier.padding(horizontal = if (big) 22.dp else 18.dp, vertical = 8.dp).defaultMinSize(minHeight = if (big) 40.dp else 28.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, fontSize = if (big) 16.sp else 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A small selectable chip-pill (40 dp): filters, sort keys, format choices. */
@Composable
fun ChoicePill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, leading: ImageVector? = null) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) cs.primary else cs.surfaceContainerHigh,
        contentColor = if (selected) cs.onPrimary else cs.onSurfaceVariant,
        modifier = modifier.height(40.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (leading != null) Icon(leading, null, Modifier.size(18.dp))
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Segmented control: equal pills inside a track. Use it for 2–4 exclusive choices. */
@Composable
fun Segmented(options: List<String>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.clip(CircleShape).background(cs.surfaceContainerLowest).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { o ->
            val on = o == selected
            Surface(
                onClick = { onSelect(o) },
                shape = CircleShape,
                color = if (on) cs.primaryContainer else Color.Transparent,
                contentColor = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                modifier = Modifier.weight(1f).height(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(o, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The floating toolbar pill (thumb-first). Centre it with a Box; see the rules at the top. */
@Composable
fun FloatingPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(
        modifier = modifier.shadow(10.dp, CircleShape, clip = false),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** An icon-over-label action inside a full-width toolbar pill (Select, viewers). */
@Composable
fun RowScope.ToolbarAction(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Color.Unspecified, enabled: Boolean = true, selected: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        color = if (selected) cs.primaryContainer else Color.Transparent,
        contentColor = if (selected) cs.onPrimaryContainer else if (tint != Color.Unspecified) tint else LocalContentColorOrOnSurface(),
        modifier = Modifier.weight(1f).height(60.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(22.dp))
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LocalContentColorOrOnSurface(): Color = androidx.compose.material3.LocalContentColor.current

/**
 * One UI style expanded header (Iwan, 2026-11-30: "make the title and title spacing bigger like
 * in samsung one ui"): a large title is set low in a tall space, so the top of the screen stays
 * calm and the content starts within thumb reach; the parallax then drifts and fades it away.
 */
object TitleSpace {
    /** The large title block is at least this share of the screen's height, title at its bottom. */
    const val SHARE = 0.22f
    val MIN = 96.dp
    val MAX = 280.dp

    fun of(screenHeight: Dp): Dp = (screenHeight * SHARE).coerceIn(MIN, MAX)
}

/** Big Expressive page title with an optional line under it. */
@Composable
fun ScreenTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier, large: Boolean = true) {
    val minHeight = if (large) TitleSpace.of(LocalConfiguration.current.screenHeightDp.dp) else 0.dp
    Column(
        modifier.heightIn(min = minHeight).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        Text(
            title,
            style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Upper-case accent caption above a group ("STORAGE", "NETWORK"). */
@Composable
fun SectionCap(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier.padding(horizontal = 8.dp),
        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Section heading inside a screen ("Recent", "This week"). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
}

/**
 * Grouped rows: big outer corners (22 dp) on the first and last row, small (6 dp) between, 2 dp
 * gaps. Call [GroupScope.Row] for each row.
 */
@Composable
fun Group(modifier: Modifier = Modifier, content: GroupScope.() -> Unit) {
    val rows = GroupScope().apply(content).rows
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEachIndexed { i, row ->
            val shape = groupShape(i, rows.size)
            Box(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)) { row() }
        }
    }
}

class GroupScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun item(content: @Composable () -> Unit) { rows += content }
}

fun groupShape(index: Int, count: Int): Shape = when {
    count == 1 -> RoundedCornerShape(22.dp)
    index == 0 -> RoundedCornerShape(22.dp, 22.dp, 6.dp, 6.dp)
    index == count - 1 -> RoundedCornerShape(6.dp, 6.dp, 22.dp, 22.dp)
    else -> RoundedCornerShape(6.dp)
}

/** One row of a [Group] or list: leading slot, title, optional subtitle, trailing slot. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    titleMaxLines: Int = 1,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
) {
    val cs = MaterialTheme.colorScheme
    val clickMod = when {
        onClick != null || onLongClick != null -> Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick, role = Role.Button)
        else -> Modifier
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(if (selected) cs.primaryContainer else Color.Transparent)
            .then(clickMod)
            .heightIn(min = 64.dp)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
            )
            if (subtitle != null) {
                Text(
                    subtitle, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) trailing()
    }
}

/** A row with a switch; the whole row toggles. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Switch) { onChange(!checked) }
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant)
        }
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = cs.onPrimary, checkedTrackColor = cs.primary,
                uncheckedThumbColor = cs.outline, uncheckedTrackColor = cs.surfaceContainerHigh, uncheckedBorderColor = cs.outline,
            ),
        )
    }
}

/** A tonal card with a title and body; [accent] uses primaryContainer (notes, warnings). */
@Composable
fun NoteCard(text: String, modifier: Modifier = Modifier, title: String? = null, accent: Boolean = true, icon: ImageVector? = null) {
    val cs = MaterialTheme.colorScheme
    val bg = if (accent) cs.primaryContainer else cs.surfaceContainer
    val fg = if (accent) cs.onPrimaryContainer else cs.onSurface
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(bg).padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (title != null) Text(title, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(text, color = if (accent) fg else cs.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

/** A round checkbox (26 dp) that matches the canvas: outline when off, filled accent with a tick when on. */
@Composable
fun RoundCheck(checked: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (checked) cs.primary else Color.Transparent)
            .then(if (checked) Modifier else Modifier.border(2.dp, cs.outline, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(Icons.Rounded.Check, null, tint = cs.onPrimary, modifier = Modifier.size(18.dp))
    }
}

/** Fade at the bottom so the floating toolbar reads over content. */
@Composable
fun BottomScrim(modifier: Modifier = Modifier, height: Dp = 170.dp) {
    val bg = MaterialTheme.colorScheme.surface
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            // Mostly opaque by the time it reaches the floating bar, so rows don't read through it.
            .background(Brush.verticalGradient(0f to bg.copy(alpha = 0f), 0.42f to bg.copy(alpha = 0.9f), 1f to bg.copy(alpha = 0.97f))),
    )
}

/** A thin rounded progress bar (used for storage and transfers). */
@Composable
fun ThinBar(fraction: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, track: Color = MaterialTheme.colorScheme.surfaceContainerHigh, height: Dp = 8.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(height).clip(CircleShape).background(color))
    }
}

/** Centred message for empty lists and errors. */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

/** Vertical space helper for LazyColumn content padding under the floating bar. */
val BottomBarPadding = 150.dp

@Composable
fun ColumnScope.Gap(h: Dp) = Box(Modifier.height(h).width(1.dp))
