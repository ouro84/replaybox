package com.replaybox.app.ui

import androidx.compose.foundation.layout.height
import android.content.Context
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.profile.Profile
import com.replaybox.core.profile.ProfileResult
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** Survives a trip to the name entry: Back or a save lands on the row it concerns. */
class ProfilesUiState {
    var focusKey: String? = null
    private val requesters = HashMap<String, FocusRequester>()
    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }
}

/**
 * Paramètres > Profils (DESIGN.md « Profils page »): one row per Profil (avatar, name, « Profil
 * actuel » under the current one), then « Ajouter un Profil », or below 5 Profils the Mist note
 * that says why not. OK on a Profil opens its Options dialog (« Renommer », « Supprimer »).
 */
@Composable
fun ProfilesScreen(state: ProfilesUiState, onAdd: () -> Unit, onRename: (Profile) -> Unit) {
    val repository = ReplayboxApplication.profiles
    val profiles by repository.profiles.collectAsState()
    val current by repository.currentProfile.collectAsState()
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<Profile?>(null) }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    var refocus by remember { mutableStateOf(0) }
    val canAdd = ProfileUi.canAdd(profiles.size)

    LaunchedEffect(refocus) {
        withFrameNanos { }
        val keys = profiles.map { it.id } + listOfNotNull(ProfileUi.ADD.takeIf { canAdd })
        val target = state.focusKey?.takeIf { it in keys } ?: keys.firstOrNull() ?: return@LaunchedEffect
        runCatching { state.requester(target).requestFocus() }
    }

    SettingsColumn {
        ScreenTitle(stringResource(R.string.settings_profiles))
        Spacer(Modifier.size(TITLE_GAP))
        for (profile in profiles) {
            key(profile.id) {
                SettingsRow(
                    title = profile.name,
                    summary = stringResource(R.string.profile_current).takeIf { profile.id == current.id },
                    requester = state.requester(profile.id),
                    onFocused = { state.focusKey = profile.id },
                    onClick = { options = profile },
                    leading = { ProfileAvatar(profile.name, profile.colorIndex, AVATAR_SMALL) },
                )
            }
        }
        if (canAdd) {
            SettingsRow(
                title = stringResource(R.string.profile_add_row),
                summary = null,
                requester = state.requester(ProfileUi.ADD),
                onFocused = { state.focusKey = ProfileUi.ADD },
                onClick = onAdd,
                // On the focused row (Raised Slate itself) the plate steps down to Slate Surface.
                leading = { focused -> AddAvatar(AVATAR_SMALL, plate = if (focused) Rb.surface else Rb.surfaceRaised) },
            )
        } else {
            Text(
                text = stringResource(R.string.profile_limit, Profiles.MAX_LIVE),
                style = RbType.body,
                color = Rb.textSecondary,
                modifier = Modifier.textWidth(ROW_WIDTH).padding(top = ROW_GAP / 2 + 4.dp),
            )
        }
    }

    options?.let { profile ->
        val rename = stringResource(R.string.profile_rename)
        val delete = stringResource(R.string.profile_delete)
        ActionDialog(
            title = profile.name,
            hint = null,
            actions = ProfileUi.options(profiles.size).map { option ->
                when (option) {
                    ProfileOption.RENAME -> DialogAction(rename) {
                        options = null
                        onRename(profile)
                    }
                    ProfileOption.DELETE -> DialogAction(delete) {
                        options = null
                        deleting = profile
                    }
                }
            },
            onDismiss = { options = null },
        )
    }

    deleting?.let { profile ->
        ActionDialog(
            title = stringResource(R.string.profile_delete_title, profile.name),
            hint = stringResource(R.string.profile_delete_hint),
            actions = listOf(
                DialogAction(stringResource(R.string.profile_delete)) {
                    deleting = null
                    val before = profiles
                    state.focusKey = ProfileUi.focusAfterDelete(before, profile.id)
                    scope.launch {
                        // Deleting the current Profil switches this device to another one; Home
                        // and the settings follow currentProfile (MainActivity, ProfileSettingsStore).
                        withContext(Dispatchers.IO) { repository.delete(profile.id) }
                        refocus++
                    }
                },
            ),
            onDismiss = { deleting = null },
        )
    }
}

/**
 * « Nouveau Profil » / « Renommer » (DESIGN.md « Name entry »): the live avatar preview, the name in
 * Display Compact, the error line in Soft Coral and « Enregistrer ». The box types with the Search
 * keyboard plus two accent rows ([NameKeyboard]); mobile uses the system keyboard.
 * [profileId] null creates a Profil; [onSaved] gets the created or renamed one.
 */
@Composable
fun ProfileNameScreen(profileId: String?, onSaved: (Profile) -> Unit, onGone: () -> Unit) {
    val repository = ReplayboxApplication.profiles
    val original = remember(profileId) { profileId?.let { id -> repository.profiles.value.firstOrNull { it.id == id } } }
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var message by remember { mutableStateOf<NameMessage?>(null) }
    val colorIndex = remember {
        original?.colorIndex ?: ProfileUi.newColor(repository.profiles.value.map { it.colorIndex }, Random.Default)
    }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val placeholder = original?.name ?: stringResource(R.string.profile_new_title)

    fun save() {
        if (saving) return
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (profileId == null) repository.create(name, colorIndex) else repository.rename(profileId, name)
            }
            saving = false
            when (result) {
                is ProfileResult.Done -> {
                    // Mobile: the system keyboard closes with the screen, never left over the next
                    // one; on an error it stays up for the correction.
                    view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
                    onSaved(result.profile)
                }
                ProfileResult.Unknown -> onGone()
                else -> message = ProfileUi.message(result)
            }
        }
    }

    if (LocalMobile.current) {
        Column(
            Modifier
                .mobileVerticalScroll()
                .padding(start = Rb.contentStart, top = Rb.safeTop + 8.dp, end = Rb.safeHorizontal),
        ) {
            if (isPortraitLayout) {
                ScreenTitle(stringResource(if (profileId == null) R.string.profile_new_title else R.string.profile_rename))
                Spacer(Modifier.height(16.dp))
            }
            NamePreview(name, colorIndex) { modifier ->
                NameField(
                    name = name,
                    hint = placeholder,
                    onName = {
                        name = it
                        message = null
                    },
                    onDone = ::save,
                    modifier = modifier,
                )
            }
            NameError(message)
            SaveButton(remember { FocusRequester() }, Modifier.padding(top = 24.dp).then(if (isPortraitLayout) Modifier.fillMaxWidth() else Modifier), ::save)
        }
        return
    }

    val requesters = remember { HashMap<String, FocusRequester>() }
    fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    var lastKey by remember { mutableStateOf(NameKeyboard.first.focusKey) }
    val stay: () -> Boolean = { true }
    Row(Modifier.padding(start = Rb.contentStart, top = Rb.safeTop + 8.dp, end = Rb.safeHorizontal)) {
        Column(Modifier.width(KEYBOARD_WIDTH), verticalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            NameKeyboard.rows.forEachIndexed { rowIndex, row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                    row.forEachIndexed { column, keyboardKey ->
                        KeyButton(
                            label = when (keyboardKey) {
                                is KeyboardKey.Letter -> keyboardKey.char.toString()
                                KeyboardKey.Space -> stringResource(R.string.key_space)
                                KeyboardKey.Delete -> stringResource(R.string.key_delete)
                            },
                            requester = requester(keyboardKey.focusKey),
                            onFocused = { lastKey = keyboardKey.focusKey },
                            modifier = Modifier
                                .weight(1f)
                                .dpad(
                                    left = if (column == 0) stay else null,
                                    right = if (NameKeyboard.isLastColumn(keyboardKey)) {
                                        { runCatching { requester(SAVE).requestFocus() }.isSuccess }
                                    } else {
                                        null
                                    },
                                    up = if (rowIndex == 0) stay else null,
                                    down = if (rowIndex == NameKeyboard.rows.lastIndex) stay else null,
                                ),
                            onClick = {
                                name = NameKeyboard.type(name, keyboardKey)
                                message = null
                            },
                        )
                    }
                }
            }
        }
        Column(Modifier.padding(start = 36.dp)) {
            NamePreview(name, colorIndex) { modifier ->
                Text(
                    text = name.ifEmpty { placeholder },
                    style = RbType.displayCompact,
                    color = if (name.isEmpty()) Rb.textSecondary else Rb.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = modifier,
                )
            }
            NameError(message)
            SaveButton(
                requester(SAVE),
                Modifier
                    .padding(top = 24.dp)
                    .dpad(
                        left = { runCatching { requester(lastKey).requestFocus() }.isSuccess },
                        right = stay,
                        up = stay,
                        down = stay,
                    ),
                ::save,
            )
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { requester(NameKeyboard.first.focusKey).requestFocus() }
    }
}

/** The avatar preview, then the name (typed text or field) 20 dp to its right, centred on it. */
@Composable
private fun NamePreview(name: String, colorIndex: Int, text: @Composable (Modifier) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // An empty name leaves the plate without a letter until the first key.
        ProfileAvatar(name, colorIndex, AVATAR_LARGE)
        Spacer(Modifier.width(20.dp))
        text(Modifier.weight(1f))
    }
}

@Composable
private fun NameError(message: NameMessage?) {
    val text = when (message) {
        NameMessage.EMPTY -> stringResource(R.string.profile_error_empty)
        NameMessage.TAKEN -> stringResource(R.string.profile_error_taken)
        NameMessage.LIMIT -> stringResource(R.string.profile_limit, Profiles.MAX_LIVE)
        null -> null
    }
    // The line keeps its height when empty, so « Enregistrer » never jumps.
    Text(
        text = text.orEmpty(),
        style = RbType.body,
        color = Rb.error,
        maxLines = 2,
        // TalkBack reads the message as it appears, the focus staying on the keyboard.
        modifier = Modifier
            .padding(top = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun SaveButton(requester: FocusRequester, modifier: Modifier, onClick: () -> Unit) {
    PanelButton(
        label = stringResource(R.string.profile_save),
        icon = null,
        requester = requester,
        modifier = modifier,
        onClick = onClick,
    )
}

/**
 * The name on mobile: the system keyboard in a one-line field (an EditText, as SearchField, so the
 * landscape IME does not go fullscreen), Display Compact, cut at [Profiles.NAME_MAX_LENGTH].
 */
@Composable
private fun NameField(name: String, hint: String, onName: (String) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val textPx = with(LocalDensity.current) { RbType.displayCompact.fontSize.toPx() }
    val currentOnName by rememberUpdatedState(onName)
    val currentOnDone by rememberUpdatedState(onDone)
    // The window's token, not the field's: the field is already detached when this screen leaves.
    val rootView = LocalView.current
    DisposableEffect(Unit) {
        onDispose { hideKeyboard(rootView.context, rootView) }
    }
    AndroidView(
        modifier = modifier,
        update = { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx) },
        factory = { context ->
            EditText(context).apply {
                background = null
                setPadding(0, 0, 0, 0)
                setSingleLine()
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                filters = arrayOf(InputFilter.LengthFilter(Profiles.NAME_MAX_LENGTH))
                setTextColor(Rb.text.toArgb())
                setHintTextColor(Rb.textSecondary.toArgb())
                this.hint = hint
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)
                typeface = Typeface.DEFAULT_BOLD
                setText(name)
                setSelection(text.length)
                doAfterTextChanged { currentOnName(NameKeyboard.fromText(it?.toString().orEmpty())) }
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                    currentOnDone()
                    true
                }
                post {
                    // Already left (a quick Back): no keyboard over the screen underneath.
                    if (!isAttachedToWindow) return@post
                    requestFocus()
                    context.getSystemService(InputMethodManager::class.java)
                        ?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        },
    )
}

private fun hideKeyboard(context: Context, view: android.view.View) {
    context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
}

private const val SAVE = "profile:save"
