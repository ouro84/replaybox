package com.replaybox.app.profile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.profile.FakeProfileDao
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 1.0 subtitle and audio settings (SharedPreferences `playback` and `subtitles`) become the
 * « Foyer » Profile's at the first 1.1 launch, once; the max quality stays device-wide.
 */
@RunWith(AndroidJUnit4::class)
class LegacySettingsImportTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val playback = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val subtitles = context.getSharedPreferences("subtitles", Context.MODE_PRIVATE)
    private val dao = FakeProfileDao()
    private val import = LegacySettingsImport(context, dao)

    @Test
    fun `the 1_0 settings move to Foyer and leave the old files, max quality excepted`() = runBlocking<Unit> {
        playback.edit()
            .putString("audio", "ORIGINAL")
            .putInt("max_height", 720)
            .putBoolean("subtitles_on", false)
            .putString("subtitle_kind", "HEARING_IMPAIRED")
            .commit()
        subtitles.edit().putString("size", "XLARGE").putString("background", "OUTLINE").commit()

        import.run()

        assertThat(dao.settingsRows.getValue(Profiles.FOYER_ID)).isEqualTo(
            ProfileSettingsEntity(Profiles.FOYER_ID, false, "HEARING_IMPAIRED", "XLARGE", "OUTLINE", "ORIGINAL", Profiles.PRISTINE_AT),
        )
        assertThat(playback.all).containsExactly("max_height", 720)
        assertThat(subtitles.all).isEmpty()
    }

    @Test
    fun `missing keys keep today's defaults`() = runBlocking<Unit> {
        subtitles.edit().putString("size", "NORMAL").commit()

        import.run()

        assertThat(dao.settingsRows.getValue(Profiles.FOYER_ID)).isEqualTo(
            ProfileSettingsEntity(Profiles.FOYER_ID, true, "FRENCH", "NORMAL", "SEMI", null, Profiles.PRISTINE_AT),
        )
    }

    @Test
    fun `a fresh install imports nothing`() = runBlocking<Unit> {
        playback.edit().putInt("max_height", 1080).commit()

        import.run()

        assertThat(dao.settingsRows).isEmpty()
        assertThat(playback.all).containsExactly("max_height", 1080)
    }

    @Test
    fun `the import runs once`() = runBlocking<Unit> {
        import.run()
        subtitles.edit().putString("size", "XLARGE").commit()

        import.run()

        assertThat(dao.settingsRows).isEmpty()
    }

    @Test
    fun `a Foyer row written before the import never makes the 1_0 settings vanish`() = runBlocking<Unit> {
        dao.settingsRows[Profiles.FOYER_ID] = ProfileSettingsEntity(Profiles.FOYER_ID, true, "FRENCH", "LARGE", "SEMI", null, 1)
        subtitles.edit().putString("size", "XLARGE").commit()

        import.run()

        assertThat(dao.settingsRows.getValue(Profiles.FOYER_ID).subtitleSize).isEqualTo("XLARGE")
        assertThat(subtitles.all).isEmpty()
    }
}
