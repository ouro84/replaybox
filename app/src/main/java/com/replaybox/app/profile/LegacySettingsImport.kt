package com.replaybox.app.profile

import android.content.Context
import com.replaybox.app.ui.PlaybackPreferences
import com.replaybox.app.ui.SubtitleStyle
import com.replaybox.core.profile.ProfileDao
import com.replaybox.core.profile.Profiles
import com.replaybox.core.profile.SharedPrefsProfileSelection

/**
 * One-shot move of the 1.0 settings into the « Foyer » Profile (first 1.1 launch): the subtitle
 * and audio keys of the `playback` and `subtitles` SharedPreferences become Foyer's
 * `profile_settings` row, then leave those files. `max_height` (max quality) stays: it is
 * device-wide. A flag in the `profiles` prefs makes it run once; a fresh install has no keys and
 * keeps the defaults. The row is dated [Profiles.PRISTINE_AT]: it loses to any change synced.
 */
class LegacySettingsImport(
    private val context: Context,
    private val dao: ProfileDao,
) {
    suspend fun run() {
        val flags = context.getSharedPreferences(SharedPrefsProfileSelection.PREFS_FILE, Context.MODE_PRIVATE)
        if (flags.getBoolean(KEY_DONE, false)) return
        val playback = context.getSharedPreferences(PLAYBACK_FILE, Context.MODE_PRIVATE)
        val subtitles = context.getSharedPreferences(SUBTITLES_FILE, Context.MODE_PRIVATE)
        val found = PLAYBACK_KEYS.any(playback::contains) || SUBTITLE_KEYS.any(subtitles::contains)
        // Imported whenever the 1.0 keys exist, over any Foyer row: the keys leave the files
        // below only after their values are saved, so the household's settings never vanish.
        if (found) {
            val legacy = PlaybackPreferences.decode(
                audio = playback.getString(KEY_AUDIO, null),
                maxHeight = -1,
                subtitlesOn = playback.getBoolean(KEY_SUBTITLES_ON, true),
                subtitleKind = playback.getString(KEY_SUBTITLE_KIND, null),
            )
            val style = SubtitleStyle.decode(subtitles.getString(KEY_SIZE, null), subtitles.getString(KEY_BACKGROUND, null))
            dao.putSettings(
                ProfileSettings(legacy.subtitlesOn, legacy.subtitleKind, style, legacy.audio)
                    // Pristine: another device upgrading later never overwrites settings changed
                    // here since. Rows imported by 1.1.0 keep their import date (not told apart
                    // from a real change).
                    .toEntity(Profiles.FOYER_ID, Profiles.PRISTINE_AT),
            )
        }
        playback.edit().apply { PLAYBACK_KEYS.forEach { remove(it) } }.commit()
        subtitles.edit().apply { SUBTITLE_KEYS.forEach { remove(it) } }.commit()
        flags.edit().putBoolean(KEY_DONE, true).commit()
    }

    private companion object {
        const val KEY_DONE = "legacy_settings_imported"
        const val PLAYBACK_FILE = "playback"
        const val SUBTITLES_FILE = "subtitles"
        const val KEY_AUDIO = "audio"
        const val KEY_SUBTITLES_ON = "subtitles_on"
        const val KEY_SUBTITLE_KIND = "subtitle_kind"
        const val KEY_SIZE = "size"
        const val KEY_BACKGROUND = "background"
        val PLAYBACK_KEYS = listOf(KEY_AUDIO, KEY_SUBTITLES_ON, KEY_SUBTITLE_KIND)
        val SUBTITLE_KEYS = listOf(KEY_SIZE, KEY_BACKGROUND)
    }
}
