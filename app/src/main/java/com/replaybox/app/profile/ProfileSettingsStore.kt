package com.replaybox.app.profile

import com.replaybox.app.ui.SubtitleStyle
import com.replaybox.core.profile.Profile
import com.replaybox.core.profile.ProfileDao
import com.replaybox.core.profile.ProfileValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The current Profile's [ProfileSettings], held in memory so the player reads them without a
 * database call (`PlaybackPreferenceStore.load()` is synchronous; Room never runs on the main
 * thread). [ProfileValue] has the rules: on every switch of [currentProfile] both flows change, so
 * the player and the Paramètres preview follow live. Nothing loads before [ready] returns (startup:
 * Profiles loaded, 1.0 settings imported).
 */
class ProfileSettingsStore(
    dao: ProfileDao,
    currentProfile: StateFlow<Profile>,
    scope: CoroutineScope,
    clock: () -> Long = { System.currentTimeMillis() },
    ready: suspend () -> Unit = {},
) {
    private val _subtitleStyle = MutableStateFlow(ProfileSettings().subtitleStyle)

    /** [settings]' subtitle legibility on its own, for the SubtitleStyleStore seam. */
    val subtitleStyle: StateFlow<SubtitleStyle> = _subtitleStyle.asStateFlow()

    private val stored = ProfileValue(
        empty = ProfileSettings(),
        read = { id -> ProfileSettings.of(dao.settings(id)) },
        write = { id, settings, at -> dao.putSettings(settings.toEntity(id, at)) },
        currentProfile = currentProfile,
        scope = scope,
        clock = clock,
        ready = ready,
        onPublish = { _subtitleStyle.value = it.subtitleStyle },
    )

    val settings: StateFlow<ProfileSettings> get() = stored.value

    /** Returns once [settings] holds the current Profile's stored values, or the defaults when they cannot be read. */
    suspend fun awaitLoaded() = stored.awaitLoaded()

    fun update(transform: (ProfileSettings) -> ProfileSettings) = stored.update(transform)

    /** After a Sync wrote the settings: the player and Paramètres follow. */
    suspend fun reload() = stored.reload()
}
