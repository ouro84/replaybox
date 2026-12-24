package com.replaybox.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.core.profile.Profile

/** Where the picker was opened: Back asks to leave at a cold start, and only closes from the rail. */
enum class PickerOrigin { COLD_START, RAIL }

/** Survives the trip to « Nouveau Profil »: Back lands on « + », a save on the new Profil. */
class PickerUiState {
    var focusKey: String? = null

    /** Bumped when the picker shows again or a dialog over it closes: focus goes back on [focusKey]. */
    var refocus by mutableStateOf(0)
        private set

    fun focusAgain() {
        refocus += 1
    }

    private val requesters = HashMap<String, FocusRequester>()
    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }
}

/**
 * « Qui regarde ? » (DESIGN.md « Profil picker »): the title in Display, one centred row of
 * avatars with their names, the « + » tile below 5 Profils, then « Gérer les Profils ». Drawn by
 * MainActivity over the screens on Night Ground; focus stays inside (moves never reach the screen
 * underneath) and taps never fall through.
 */
@OptIn(ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ProfilePicker(
    state: PickerUiState,
    profiles: List<Profile>,
    currentId: String,
    onPick: (Profile) -> Unit,
    onAdd: () -> Unit,
    onManage: () -> Unit,
    onBack: () -> Unit,
    backCloses: Boolean,
    active: Boolean,
) {
    // The focus trap below also holds a programmatic request from the screen underneath: release
    // focus before handing over, or Home (or the screen back on top) cannot take it while the
    // picker fades out. Only an action that closes the picker lets go: Back at a cold start
    // (« Quitter Replaybox ? ») keeps it on the avatar.
    val focusManager = LocalFocusManager.current
    fun release(action: () -> Unit) {
        focusManager.clearFocus(force = true)
        action()
    }
    // Off while it fades out under « Nouveau Profil »: Back there belongs to that screen.
    BackHandler(enabled = active) { if (backCloses) release(onBack) else onBack() }
    val canAdd = ProfileUi.canAdd(profiles.size)
    val keys = profiles.map { it.id } + listOfNotNull(ProfileUi.ADD.takeIf { canAdd })
    val stay: () -> Boolean = { true }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Rb.ground)
            .pointerInput(Unit) { detectTapGestures { } }
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.Center,
    ) {
        // Six 120 dp tiles need 820 dp: a narrower landscape phone shrinks them all alike. Portrait
        // has three per row, two rows at most.
        val perRow = ProfileUi.pickerTilesPerRow(isPortraitLayout, keys.size)
        val tile = minOf(AVATAR_LARGE, (maxWidth - Rb.safeHorizontal * 2 - Rb.cardGap * (perRow - 1)) / perRow)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.profile_picker_title), style = RbType.display, color = Rb.text)
            Column(
                Modifier.padding(top = PICKER_TITLE_GAP),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                keys.chunked(perRow).forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Rb.cardGap), verticalAlignment = Alignment.Top) {
                        row.forEachIndexed { index, id ->
                            key(id) {
                                // Focus stays inside the picker, whatever the edge.
                                val inside = Modifier.dpad(
                                    left = if (index == 0) stay else null,
                                    right = if (index == row.lastIndex) stay else null,
                                    up = if (rowIndex == 0) stay else null,
                                )
                                val profile = profiles.firstOrNull { it.id == id }
                                PickerTile(
                                    label = profile?.name ?: stringResource(R.string.profile_add),
                                    size = tile,
                                    requester = state.requester(id),
                                    modifier = inside,
                                    onFocused = { state.focusKey = id },
                                    onClick = { release { if (profile != null) onPick(profile) else onAdd() } },
                                ) { if (profile != null) ProfileAvatar(profile.name, profile.colorIndex, tile) else AddAvatar(tile) }
                            }
                        }
                    }
                }
            }
            PanelButton(
                label = stringResource(R.string.profile_manage),
                icon = null,
                requester = state.requester(MANAGE),
                modifier = Modifier
                    .padding(top = PICKER_TITLE_GAP)
                    .dpad(left = stay, right = stay, down = stay),
                onClick = { release(onManage) },
            )
        }
    }
    // Again when a D-pad key ends touch mode (mobile): a request made in touch mode focuses nothing.
    val inputMode = LocalInputModeManager.current.inputMode
    LaunchedEffect(inputMode, state.refocus) {
        withFrameNanos { }
        val target = state.focusKey?.takeIf { it in keys } ?: ProfileUi.pickerFocus(profiles, currentId, null)
        runCatching { state.requester(target).requestFocus() }
    }
}

/** An avatar (or the « + » plate) with its name 14 dp below; card focus: 1.1 lift and the white ring. */
@Composable
private fun PickerTile(
    label: String,
    size: Dp,
    requester: FocusRequester,
    modifier: Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    avatar: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale = focusScale(focused)
    Column(
        modifier = modifier
            .width(size)
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.scale(scale).focusRing(focused, 10.dp)) { avatar() }
        Text(
            text = label,
            style = RbType.cardTitle,
            color = if (focused) Rb.text else Rb.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

private const val MANAGE = "profile:manage"

/** Title to row and row to « Gérer les Profils »: the Genres title-to-grid gap. */
private val PICKER_TITLE_GAP = 28.dp
