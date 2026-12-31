package com.replaybox.app.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.core.profile.Profile
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow

enum class RailDestination { HOME, LIVE, GENRES, SEARCH, DOWNLOADS, SETTINGS }

/** Where a rail destination lands: always on top of Home, so Back from it returns to Home. */
object RailNavigation {
    fun stackFor(destination: RailDestination): List<Screen> = when (destination) {
        RailDestination.HOME -> listOf(Screen.Home)
        RailDestination.LIVE -> listOf(Screen.Home, Screen.LiveChannels)
        RailDestination.GENRES -> listOf(Screen.Home, Screen.Genres)
        RailDestination.SEARCH -> listOf(Screen.Home, Screen.Search)
        RailDestination.DOWNLOADS -> listOf(Screen.Home, Screen.Downloads)
        RailDestination.SETTINGS -> listOf(Screen.Home, Screen.Settings)
    }

    /**
     * The stack after tapping [destination] on a rail shown over [stack]; null when that
     * destination is already on screen (re-tapping Recherche must not swap its state under the field).
     */
    fun next(stack: List<Screen>, destination: RailDestination): List<Screen>? =
        stackFor(destination).takeIf { it != stack }

    /**
     * The rail item to highlight over [stack]: the destination of the root-most screen that belongs
     * to one (Home and a Programme belong to none, so they fall back to Home). Null in the player,
     * which has no rail.
     */
    fun destinationFor(stack: List<Screen>): RailDestination? {
        if (stack.lastOrNull().let { it is Screen.Player || it is Screen.Live }) return null
        return stack.firstNotNullOfOrNull { screen ->
            when (screen) {
                is Screen.LiveChannels -> RailDestination.LIVE
                is Screen.Genres, is Screen.GenreGrid -> RailDestination.GENRES
                is Screen.Search -> RailDestination.SEARCH
                is Screen.Downloads -> RailDestination.DOWNLOADS
                is Screen.Settings, is Screen.SubtitleSettings, is Screen.LiveSettings, is Screen.Region, is Screen.Territory,
                is Screen.ProviderDetail, is Screen.About, is Screen.Profiles, is Screen.Sync -> RailDestination.SETTINGS
                // « Nouveau Profil » from the picker belongs to no destination (Home, like a Programme).
                is Screen.ProfileName -> RailDestination.SETTINGS.takeIf { !screen.fromPicker }
                is Screen.Home, is Screen.ShowDetail, is Screen.Player, is Screen.Live -> null
            }
        } ?: RailDestination.HOME
    }

    /** The back arrow shows wherever the rail does, except on the Home root. */
    fun showsBack(stack: List<Screen>): Boolean =
        destinationFor(stack) != null && stack != listOf(Screen.Home)

    /**
     * True when [destination]'s root is a strict prefix of [stack]: tapping it returns to that root
     * with its state (Back from a Programme opened from Recherche), not a fresh visit.
     */
    fun keepsState(stack: List<Screen>, destination: RailDestination): Boolean {
        val root = stackFor(destination)
        return stack.size > root.size && stack.subList(0, root.size) == root
    }
}

/**
 * The rail on every screen but Home (which draws its own) and the player, on mobile only, but on a
 * phone held upright (the bottom bar replaces it): there is
 * no D-pad LEFT back to Home there, and the back arrow stands in for the hidden navigation bar.
 * Collapsed for good (touch never focuses it). On the box these screens stay as they are.
 */
@Composable
fun BoxScope.MobileRail(
    stack: List<Screen>,
    onNavigate: (RailDestination) -> Unit,
    profile: Profile? = null,
    onProfile: () -> Unit = {},
) {
    if (!LocalMobile.current || isPortraitLayout) return
    RailNavigation.destinationFor(stack)?.let {
        NavRail(
            it,
            onNavigate,
            Modifier.align(Alignment.CenterStart),
            showBack = RailNavigation.showsBack(stack),
            profile = profile,
            onProfile = onProfile,
        )
    }
}

/**
 * Left navigation rail (Google TV / Netflix pattern): icons only while the
 * content has focus, expanded with labels over a solid panel once focus
 * moves left into it. Entering always lands on the current destination.
 * With [showBack] a « Retour » arrow (system Back) sits in the slot above Accueil; the destinations
 * stay where they are without it. With a [profile] (2 Profils or more), its round avatar takes the
 * first slot, above « Retour », and everything below moves down one slot; OK opens the picker.
 */
@OptIn(ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NavRail(
    current: RailDestination,
    onNavigate: (RailDestination) -> Unit,
    modifier: Modifier = Modifier,
    onExpandedChange: (Boolean) -> Unit = {},
    showBack: Boolean = false,
    profile: Profile? = null,
    onProfile: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    val width by animateDpAsState(
        targetValue = if (expanded) Rb.railExpanded else Rb.railCollapsed,
        animationSpec = tween(Rb.FOCUS_MS),
        label = "railWidth",
    )
    val currentRequester = remember { FocusRequester() }
    val mobile = LocalMobile.current
    val destinations = RailItems.rail(mobile)
    // On a phone the avatar and « Retour » above six destinations need more than the canvas height
    // with the usual 8 dp: the gap tightens, then the items lose some height. The back slot counts
    // even when empty (Home), so the destinations never move. A window still too short scrolls.
    val slots = destinations.size + 1 + if (profile != null) 1 else 0
    val room = if (mobile) canvasHeight() - Rb.safeTop - Rb.safeBottom else 0.dp
    val gap = if (mobile) LocalRail.current.gap(slots, room) else RailMetrics.GAP
    val height = if (mobile) LocalRail.current.slot(slots, room) else LocalRail.current.item
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(width)
            .background(if (expanded) Rb.surface else Rb.ground)
            .onFocusChanged {
                if (expanded != it.hasFocus) onExpandedChange(it.hasFocus)
                expanded = it.hasFocus
            }
            .focusProperties { enter = { currentRequester } }
            .focusGroup()
            // Mobile: the opaque rail takes the taps between and below its items; content scrolled
            // under it (a Programme's Saison pills) stays out of reach. Items still take their own.
            .then(if (mobile) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
            .mobileVerticalScroll()
            // The back slot comes out of the top padding: the destinations never move.
            .padding(
                top = Rb.safeTop + LocalRail.current.topPadding(showBack, gap, height),
                start = RailMetrics.INSET,
                end = RailMetrics.INSET,
                bottom = if (mobile) Rb.safeBottom else 0.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (profile != null) RailAvatar(profile, height, expanded, onProfile)
        if (showBack) {
            val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            // Never selected and never the focus entry: Mist icon on the ground, no pill.
            RailItem(
                icon = Icons.Filled.ArrowBack,
                label = stringResource(R.string.back),
                selected = false,
                expanded = expanded,
                height = height,
                modifier = Modifier,
                onClick = { dispatcher?.onBackPressed() },
            )
        }
        for ((destination, icon, label) in destinations) {
            RailItem(
                icon = icon,
                label = stringResource(label),
                selected = destination == current,
                expanded = expanded,
                height = height,
                modifier = if (destination == current) Modifier.focusRequester(currentRequester) else Modifier,
                onClick = { onNavigate(destination) },
            )
        }
    }
}

/** The destinations as drawn, in order: icon and label. */
internal object RailItems {
    data class Item(val destination: RailDestination, val icon: ImageVector, val label: Int)

    val all = listOf(
        Item(RailDestination.HOME, Icons.Filled.Home, R.string.nav_home),
        Item(RailDestination.LIVE, LiveIcon, R.string.nav_live),
        Item(RailDestination.GENRES, GenresIcon, R.string.nav_genres),
        Item(RailDestination.SEARCH, Icons.Filled.Search, R.string.nav_search),
        Item(RailDestination.DOWNLOADS, DownloadIcon, R.string.downloads_title),
        Item(RailDestination.SETTINGS, Icons.Filled.Settings, R.string.nav_settings),
    )

    /** The box downloads nothing. */
    fun rail(mobile: Boolean) = if (mobile) all else all.filter { it.destination != RailDestination.DOWNLOADS }

    /** Portrait: Paramètres sits at the top right instead. */
    val bottomBar = all.filter { it.destination != RailDestination.SETTINGS }
}

@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    height: Dp,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val background = when {
        focused -> Rb.focus
        selected -> Rb.surfaceRaised
        else -> null
    }
    val tint = when {
        focused -> Rb.onFocus
        selected -> Rb.accent
        else -> Rb.textSecondary
    }
    // Focus is never shown by color alone (PRODUCT.md): the white pill also lifts.
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "railItem")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .scale(scale)
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick)
            .then(if (background != null) Modifier.background(background, Rb.pillShape) else Modifier)
            .padding(start = LocalRail.current.iconStart, end = RailMetrics.INSET),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val iconSize = LocalRail.current.icon
        Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = if (expanded) null else label,
                tint = tint,
                modifier = Modifier.size(iconSize),
            )
        }
        AnimatedVisibility(visible = expanded, enter = fadeIn(tween(Rb.FOCUS_MS)), exit = fadeOut(tween(100))) {
            Row {
                Spacer(Modifier.width(16.dp))
                Text(
                    text = label,
                    style = RbType.bodyStrong,
                    color = if (focused) Rb.onFocus else if (selected) Rb.text else Rb.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The current Profil in the rail (DESIGN.md « Navigation »): a round avatar filling the 48 dp pill
 * slot, never selected (no amber, no pill). Focus keeps the avatar colour and adds the white ring
 * and the 1.06 lift; expanded, the Profil name follows like a destination label.
 */
@Composable
private fun RailAvatar(profile: Profile, item: Dp, expanded: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "railAvatar")
    val description = stringResource(R.string.profile_switch, profile.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(item)
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick)
            // One spoken label, « Zoé, changer de Profil », whether the name shows or not.
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProfileAvatar(
            name = profile.name,
            colorIndex = profile.colorIndex,
            size = item,
            round = true,
            modifier = Modifier
                .scale(scale)
                .drawWithContent {
                    drawContent()
                    if (focused) {
                        val stroke = Rb.focusOutline.toPx()
                        drawCircle(
                            color = Rb.focus,
                            radius = size.minDimension / 2 + RING_GAP.toPx() + stroke / 2,
                            style = Stroke(width = stroke),
                        )
                    }
                },
        )
        AnimatedVisibility(visible = expanded, enter = fadeIn(tween(Rb.FOCUS_MS)), exit = fadeOut(tween(100))) {
            Row {
                Spacer(Modifier.width(16.dp))
                Text(
                    text = profile.name,
                    style = RbType.bodyStrong,
                    color = Rb.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The ring's gap to the avatar, as on cards (The Concentric Ring Rule). */
private val RING_GAP = 3.dp

/**
 * Material « Live TV » (filled): a television with its aerial and a play triangle. Drawn from its
 * path, like [GenresIcon].
 */
private val LiveIcon: ImageVector = materialIcon(name = "Filled.LiveTv") {
    materialPath {
        moveTo(21f, 6f)
        horizontalLineToRelative(-7.59f)
        lineToRelative(3.29f, -3.29f)
        lineTo(16f, 2f)
        lineToRelative(-4f, 4f)
        lineToRelative(-4f, -4f)
        lineToRelative(-0.71f, 0.71f)
        lineTo(10.59f, 6f)
        horizontalLineTo(3f)
        curveToRelative(-1.1f, 0f, -2f, 0.89f, -2f, 2f)
        verticalLineToRelative(12f)
        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
        horizontalLineToRelative(18f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
        verticalLineTo(8f)
        curveToRelative(0f, -1.11f, -0.9f, -2f, -2f, -2f)
        close()
        moveTo(21f, 20f)
        horizontalLineTo(3f)
        verticalLineTo(8f)
        horizontalLineToRelative(18f)
        verticalLineToRelative(12f)
        close()
        moveTo(9f, 10f)
        verticalLineToRelative(8f)
        lineToRelative(7f, -4f)
        close()
    }
}

/**
 * Material « Category » (filled): triangle, circle and square, the Material icon for
 * categories. Drawn from its path because the extended icon set is not a dependency.
 */
private val GenresIcon: ImageVector = materialIcon(name = "Filled.Category") {
    materialPath {
        moveTo(12f, 2f)
        lineToRelative(-5.5f, 9f)
        horizontalLineToRelative(11f)
        close()
    }
    materialPath {
        moveTo(17.5f, 17.5f)
        moveToRelative(-4.5f, 0f)
        arcToRelative(4.5f, 4.5f, 0f, true, true, 9f, 0f)
        arcToRelative(4.5f, 4.5f, 0f, true, true, -9f, 0f)
    }
    materialPath {
        moveTo(3f, 13.5f)
        horizontalLineToRelative(8f)
        verticalLineToRelative(8f)
        horizontalLineTo(3f)
        close()
    }
}
