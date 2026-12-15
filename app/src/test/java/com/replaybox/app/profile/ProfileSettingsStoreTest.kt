package com.replaybox.app.profile

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.AudioKind
import com.replaybox.app.ui.PlaybackPreferences
import com.replaybox.app.ui.ProfilePlaybackPreferenceStore
import com.replaybox.app.ui.ProfileSubtitleStyleStore
import com.replaybox.app.ui.QualityCapStore
import com.replaybox.app.ui.SubtitleBackground
import com.replaybox.app.ui.SubtitleKind
import com.replaybox.app.ui.SubtitleSize
import com.replaybox.app.ui.SubtitleStyle
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.blocking
import com.replaybox.core.profile.FakeProfileDao
import com.replaybox.core.profile.Profile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Test

/**
 * Subtitles and audio track per Profile (ROADMAP « Profils »): the player and Paramètres read
 * the current Profile's settings and follow a switch live; the max quality stays device-wide.
 */
class ProfileSettingsStoreTest {

    private val anna = Profile("anna", "Anna", 0)
    private val zoe = Profile("zoe", "Zoé", 1)
    private val current = MutableStateFlow(anna)
    private val dao = FakeProfileDao()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private var now = 1_000L

    @After
    fun stop() = scope.cancel()

    private fun store(ready: suspend () -> Unit = {}) =
        ProfileSettingsStore(dao, current, scope, clock = { now }, ready = ready)

    private fun stored(profileId: String, size: String, on: Boolean = true, audio: String? = null) {
        dao.settingsRows[profileId] = ProfileSettingsEntity(profileId, on, "FRENCH", size, "OPAQUE", audio, 1)
    }

    @Test
    fun `a profile without settings gets today's defaults`() {
        val settings = store()

        assertThat(settings.settings.value).isEqualTo(ProfileSettings())
        assertThat(settings.subtitleStyle.value).isEqualTo(SubtitleStyle(SubtitleSize.LARGE, SubtitleBackground.SEMI))
        assertThat(settings.settings.value.subtitlesOn).isTrue()
        assertThat(settings.settings.value.subtitleKind).isEqualTo(SubtitleKind.FRENCH)
    }

    @Test
    fun `the current profile's stored settings load`() {
        stored("anna", "XLARGE", on = false, audio = "ORIGINAL")

        val settings = store().settings.value

        assertThat(settings.subtitleStyle).isEqualTo(SubtitleStyle(SubtitleSize.XLARGE, SubtitleBackground.OPAQUE))
        assertThat(settings.subtitlesOn).isFalse()
        assertThat(settings.audio).isEqualTo(AudioKind.ORIGINAL)
    }

    @Test
    fun `nothing loads before the startup work is done`() {
        val settings = store(ready = { stored("anna", "NORMAL") })

        assertThat(settings.subtitleStyle.value.size).isEqualTo(SubtitleSize.NORMAL)
    }

    @Test
    fun `a change shows at once and is saved for the current profile`() {
        val settings = store()
        now = 2_000L

        settings.update { it.copy(subtitlesOn = false) }

        assertThat(settings.settings.value.subtitlesOn).isFalse()
        val row = dao.settingsRows.getValue("anna")
        assertThat(row.subtitlesOn).isFalse()
        assertThat(row.updatedAt).isEqualTo(2_000L)
        assertThat(dao.settingsRows).doesNotContainKey("zoe")
    }

    @Test
    fun `switching profile swaps the settings and the subtitle style`() {
        stored("zoe", "XLARGE")
        val settings = store()
        settings.update { it.copy(subtitleStyle = SubtitleStyle(SubtitleSize.NORMAL, SubtitleBackground.OUTLINE)) }

        current.value = zoe

        assertThat(settings.subtitleStyle.value).isEqualTo(SubtitleStyle(SubtitleSize.XLARGE, SubtitleBackground.OPAQUE))
        settings.update { it.copy(audio = AudioKind.DESCRIPTION) }
        assertThat(dao.settingsRows.getValue("zoe").audio).isEqualTo("DESCRIPTION")
        assertThat(dao.settingsRows.getValue("anna").audio).isNull()

        current.value = anna

        assertThat(settings.subtitleStyle.value).isEqualTo(SubtitleStyle(SubtitleSize.NORMAL, SubtitleBackground.OUTLINE))
    }

    @Test
    fun `the subtitle style store reads and writes the current profile`() {
        val settings = store()
        val style = ProfileSubtitleStyleStore(settings)

        style.set(SubtitleStyle(SubtitleSize.XLARGE, SubtitleBackground.OPAQUE))

        assertThat(style.style.value.size).isEqualTo(SubtitleSize.XLARGE)
        assertThat(dao.settingsRows.getValue("anna").subtitleSize).isEqualTo("XLARGE")
        current.value = zoe
        assertThat(style.style.value).isEqualTo(SubtitleStyle())
    }

    @Test
    fun `playback preferences keep the quality cap device-wide`() {
        val quality = object : QualityCapStore {
            var cap: Int? = null
            override fun load(): Int? = cap
            override fun save(maxHeight: Int?) {
                cap = maxHeight
            }
        }
        val preferences = ProfilePlaybackPreferenceStore(store(), quality)

        preferences.save(
            PlaybackPreferences(audio = AudioKind.ORIGINAL, maxHeight = 720, subtitlesOn = false, subtitleKind = SubtitleKind.HEARING_IMPAIRED),
        )
        current.value = zoe

        assertThat(preferences.load()).isEqualTo(PlaybackPreferences(maxHeight = 720))
        current.value = anna
        assertThat(preferences.load()).isEqualTo(
            PlaybackPreferences(AudioKind.ORIGINAL, 720, subtitlesOn = false, subtitleKind = SubtitleKind.HEARING_IMPAIRED),
        )
    }

    @Test
    fun `a change before the first load applies to the loaded settings`() {
        stored("anna", "XLARGE")
        val gate = CompletableDeferred<Unit>()
        val settings = store(ready = { gate.await() })

        settings.update { it.copy(subtitlesOn = false) }

        assertThat(dao.settingsRows.getValue("anna").subtitlesOn).isTrue()
        gate.complete(Unit)
        assertThat(settings.settings.value.subtitlesOn).isFalse()
        assertThat(settings.subtitleStyle.value.size).isEqualTo(SubtitleSize.XLARGE)
        val row = dao.settingsRows.getValue("anna")
        assertThat(row.subtitlesOn).isFalse()
        assertThat(row.subtitleSize).isEqualTo("XLARGE")
    }

    @Test
    fun `the player can wait for the loaded settings`() {
        stored("anna", "XLARGE", on = false)
        val gate = CompletableDeferred<Unit>()
        val settings = store(ready = { gate.await() })
        val preferences = ProfilePlaybackPreferenceStore(settings, InMemoryQualityCap())
        val waiting = scope.async { preferences.awaitLoaded() }

        assertThat(waiting.isCompleted).isFalse()
        gate.complete(Unit)

        assertThat(waiting.isCompleted).isTrue()
        assertThat(preferences.load().subtitlesOn).isFalse()
    }

    @Test
    fun `a change while a switch loads is dropped, never saved to the previous profile`() {
        val settings = store()
        val zoeRead = CompletableDeferred<Unit>()
        dao.beforeSettingsRead = { id -> if (id == "zoe") zoeRead.await() }
        current.value = zoe

        settings.update { it.copy(subtitlesOn = false) }
        zoeRead.complete(Unit)

        assertThat(dao.settingsRows).isEmpty()
        assertThat(settings.settings.value.subtitlesOn).isTrue()
    }

    @Test
    fun `a failed startup step or settings read still loads, so the player never waits forever`() {
        stored("anna", "XLARGE")
        val afterFailedImport = store(ready = { error("import failed") })
        assertThat(afterFailedImport.subtitleStyle.value.size).isEqualTo(SubtitleSize.XLARGE)

        dao.beforeSettingsRead = { error("disk") }
        val afterFailedRead = store()
        val waiting = scope.async { afterFailedRead.awaitLoaded() }
        assertThat(waiting.isCompleted).isTrue()
        assertThat(afterFailedRead.settings.value).isEqualTo(ProfileSettings())
        // Unreadable settings show as the defaults and are never overwritten with them.
        afterFailedRead.update { it.copy(subtitlesOn = false) }
        assertThat(dao.settingsRows.getValue("anna").subtitleSize).isEqualTo("XLARGE")
        assertThat(dao.settingsRows.getValue("anna").subtitlesOn).isTrue()
    }

    @Test
    fun `settings a sync wrote for the current profile show at once`() {
        val settings = store()
        stored("anna", "XLARGE", on = false)

        blocking { settings.reload() }

        assertThat(settings.settings.value.subtitlesOn).isFalse()
        assertThat(settings.subtitleStyle.value.size).isEqualTo(SubtitleSize.XLARGE)
        assertThat(dao.settingsRows.getValue("anna").updatedAt).isEqualTo(1) // shown, never written back
    }

    @Test
    fun `a local change still being written wins over a sync reload`() {
        val write = CompletableDeferred<Unit>()
        val slowDao = dao
        stored("anna", "XLARGE")
        // Hold the write back: the change is shown but not stored yet.
        val held = ProfileSettingsStore(
            object : com.replaybox.core.profile.ProfileDao by slowDao {
                override suspend fun putSettings(settings: ProfileSettingsEntity) {
                    write.await()
                    slowDao.putSettings(settings)
                }
            },
            current, scope, clock = { now },
        )
        held.update { it.copy(subtitlesOn = false) }

        blocking { held.reload() }

        assertThat(held.settings.value.subtitlesOn).isFalse()
        write.complete(Unit)
        assertThat(dao.settingsRows.getValue("anna").subtitlesOn).isFalse()
    }

    @Test
    fun `a change whose write never ran does not block later sync reloads`() {
        val owned = CoroutineScope(Job() + Dispatchers.Unconfined)
        val settings = ProfileSettingsStore(dao, current, owned, clock = { now })
        owned.cancel() // the write below is never run

        settings.update { it.copy(subtitlesOn = false) }
        stored("anna", "XLARGE", on = true)
        blocking { settings.reload() }

        assertThat(settings.settings.value.subtitlesOn).isTrue()
        assertThat(settings.subtitleStyle.value.size).isEqualTo(SubtitleSize.XLARGE)
    }

    private class InMemoryQualityCap : QualityCapStore {
        var cap: Int? = null
        override fun load(): Int? = cap
        override fun save(maxHeight: Int?) {
            cap = maxHeight
        }
    }
}
