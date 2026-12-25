package com.replaybox.app.ui

import androidx.compose.ui.layout.layout
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.core.profile.Profile

// What replaces the nav rail on a phone held upright (DESIGN.md « Portrait (mobile) »).

/** Height of the bottom bar above the gesture inset. */
internal val BOTTOM_BAR_HEIGHT = 72.dp

/**
 * The bottom bar: the rail's destinations but Paramètres, which sits at the top right with the
 * Profil. [current] is lit; on Paramètres and its pages none is. [inset] is the height of Android's
 * own navigation bar, which the slate runs under.
 */
@Composable
internal fun BottomBar(current: RailDestination?, inset: Dp, onNavigate: (RailDestination) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Rb.surface)
            .padding(start = 8.dp, end = 8.dp, bottom = inset)
            .height(BOTTOM_BAR_HEIGHT)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in RailItems.bottomBar) {
            BottomBarItem(item, selected = item.destination == current, Modifier.weight(1f)) { onNavigate(item.destination) }
        }
    }
}

/** A 24 dp icon in its 64 x 32 dp pill over the label; the whole cell is the target. */
@Composable
private fun BottomBarItem(item: RailItems.Item, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "bottomBarItem")
    val label = stringResource(item.label)
    val pill = when {
        focused -> Rb.focus
        selected -> Rb.surfaceRaised
        else -> Color.Transparent
    }
    Column(
        modifier
            .height(BOTTOM_BAR_HEIGHT)
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Tab
                this.selected = selected
                onClick { onClick(); true }
            },
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.scale(scale).size(width = 64.dp, height = 32.dp).background(pill, Rb.pillShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = when {
                    focused -> Rb.onFocus
                    selected -> Rb.accent
                    else -> Rb.textSecondary
                },
                modifier = Modifier.size(24.dp),
            )
        }
        Text(label, style = RbType.cardTitle, color = if (selected || focused) Rb.text else Rb.textSecondary, maxLines = 1)
    }
}

/** What the screens' own headers need in portrait. Null everywhere else: the rail holds it all. */
@Immutable
internal class PortraitHeader(
    /** The current Profil, with 2 Profils or more. */
    val profile: Profile?,
    val onSettings: () -> Unit,
    val onProfile: () -> Unit,
)

internal val LocalPortraitHeader = staticCompositionLocalOf<PortraitHeader?> { null }

/**
 * The title of a screen. In portrait it shares its 48 dp line with Paramètres and the Profil on a
 * [root] destination, or follows the back arrow on any other; elsewhere it is the title alone.
 */
@Composable
internal fun ScreenTitle(text: String, root: Boolean = false) {
    val header = LocalPortraitHeader.current
    if (header == null) {
        Text(text, style = RbType.displayCompact, color = Rb.text)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Its glyph on the 16 dp margin, 12 dp inside the target.
            if (!root) ScreenBackArrow(Modifier.offset(x = (-12).dp))
            Text(
                text,
                style = RbType.displayCompact,
                color = Rb.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(vertical = 7.dp).semantics { heading() },
            )
            if (root) ScreenActions(header, overArt = false, Modifier.offset(x = 4.dp))
        }
    }
}

/** Paramètres, then the Profil. [overArt]: the gear takes the ground 60 % circle to read over key art. */
@Composable
internal fun ScreenActions(header: PortraitHeader, overArt: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleButton(
            Icons.Filled.Settings,
            stringResource(R.string.nav_settings),
            header.onSettings,
            plate = if (overArt) VideoScrim else Color.Transparent,
        )
        header.profile?.let { profile ->
            var focused by remember { mutableStateOf(false) }
            val description = stringResource(R.string.profile_switch, profile.name)
            Box(
                Modifier
                    .size(TARGET)
                    .onFocusChanged { focused = it.isFocused }
                    .tvClickable(header.onProfile)
                    .clearAndSetSemantics {
                        contentDescription = description
                        role = Role.Button
                        onClick { header.onProfile(); true }
                    },
                contentAlignment = Alignment.Center,
            ) {
                ProfileAvatar(
                    profile.name,
                    profile.colorIndex,
                    size = HEADER_AVATAR,
                    round = true,
                    modifier = Modifier.focusRing(focused, HEADER_AVATAR / 2),
                )
            }
        }
    }
}

/** System Back, bare: for a header on the ground. */
@Composable
private fun ScreenBackArrow(modifier: Modifier) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    CircleButton(Icons.Filled.ArrowBack, stringResource(R.string.back), { dispatcher?.onBackPressed() }, modifier, Color.Transparent)
}

/** System Back over key art, where a page has no header line of its own. */
@Composable
internal fun ArtBackArrow(modifier: Modifier) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    CircleButton(Icons.Filled.ArrowBack, stringResource(R.string.back), { dispatcher?.onBackPressed() }, modifier)
}

/** An icon in a target of 48 real dp, twice its size, on a ground 60 % circle that reads over any image; white on focus. */
@Composable
internal fun CircleButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    plate: Color = VideoScrim,
    tint: Color = Rb.text,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "circleButton")
    // Bigger in canvas dp on a landscape phone, whose canvas is scaled down.
    val target = touchTarget()
    Box(
        modifier
            .size(target)
            .scale(scale)
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick)
            .semantics { role = Role.Button }
            .background(if (focused) Rb.focus else plate, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (focused) Rb.onFocus else tint, modifier = Modifier.size(target / 2))
    }
}

/** Rows that scroll sideways reach both edges of the screen, past the [margin] their parent keeps. */
internal fun Modifier.bleed(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * extra, maxWidth = constraints.maxWidth + 2 * extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/**
 * Buttons side by side; in portrait they stack, as wide as the screen's column, since two long
 * labels do not fit a phone's width.
 */
@Composable
internal fun ButtonRow(modifier: Modifier = Modifier, buttons: @Composable (Modifier) -> Unit) {
    if (isPortraitLayout) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier.fillMaxWidth()) }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier) }
    }
}

/** Material minimum touch target; portrait draws in real dp. */
private val TARGET = 48.dp

private val HEADER_AVATAR = 36.dp
