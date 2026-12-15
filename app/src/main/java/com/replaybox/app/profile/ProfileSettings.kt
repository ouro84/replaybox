package com.replaybox.app.profile

import com.replaybox.app.ui.AudioKind
import com.replaybox.app.ui.PlaybackPreferences
import com.replaybox.app.ui.SubtitleKind
import com.replaybox.app.ui.SubtitleStyle
import com.replaybox.core.data.ProfileSettingsEntity

/**
 * What a Profile remembers for the player (ROADMAP « Profils »): subtitles on/off and kind,
 * their legibility, and the audio kind. Defaults are today's: on, French, large text on a
 * semi-opaque band, the Flux's own audio. The max quality is not here: it stays device-wide.
 */
data class ProfileSettings(
    val subtitlesOn: Boolean = true,
    /** Never [SubtitleKind.OTHER]: another language is a one-off. */
    val subtitleKind: SubtitleKind = SubtitleKind.FRENCH,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    /** Never [AudioKind.OTHER]; null keeps the Flux's default track. */
    val audio: AudioKind? = null,
) {
    fun toEntity(profileId: String, at: Long) = ProfileSettingsEntity(
        profileId = profileId,
        subtitlesOn = subtitlesOn,
        subtitleKind = subtitleKind.name,
        subtitleSize = subtitleStyle.size.name,
        subtitleBackground = subtitleStyle.background.name,
        audio = audio?.name,
        updatedAt = at,
    )

    companion object {
        /** A stored row, unknown values falling back to the defaults; no row means the defaults. */
        fun of(entity: ProfileSettingsEntity?): ProfileSettings {
            if (entity == null) return ProfileSettings()
            val playback = PlaybackPreferences.decode(entity.audio, NO_CAP, entity.subtitlesOn, entity.subtitleKind)
            return ProfileSettings(
                subtitlesOn = playback.subtitlesOn,
                subtitleKind = playback.subtitleKind,
                subtitleStyle = SubtitleStyle.decode(entity.subtitleSize, entity.subtitleBackground),
                audio = playback.audio,
            )
        }

        private const val NO_CAP = -1
    }
}
