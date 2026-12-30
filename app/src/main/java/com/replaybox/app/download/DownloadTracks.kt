package com.replaybox.app.download

import com.replaybox.app.ui.AudioKind
import com.replaybox.app.ui.PlaybackChoices
import com.replaybox.app.ui.SubtitleKind
import com.replaybox.app.ui.TrackKind
import com.replaybox.app.ui.TrackRef

/** The tracks a Téléchargement keeps, by the kinds the Options panel names ([PlaybackChoices]). */
internal object DownloadTracks {
    const val MAX_HEIGHT = 720

    /**
     * [roles]: see [PlaybackChoices.audio]. [description]: the Profile listens to the audio description.
     * [bitrate] tells apart several versions of the same picture or sound: the best one is kept.
     */
    fun choose(tracks: List<TrackRef>, roles: Boolean, description: Boolean, bitrate: (TrackRef) -> Int): List<TrackRef> =
        listOfNotNull(video(tracks, bitrate)) + audio(tracks, roles, description, bitrate) + subtitles(tracks, roles)

    private fun video(tracks: List<TrackRef>, bitrate: (TrackRef) -> Int): TrackRef? {
        val all = tracks.filter { it.type == TrackKind.VIDEO }
        val fitting = all.filter { it.height <= MAX_HEIGHT }
        val height = fitting.maxOfOrNull { it.height } ?: all.minOfOrNull { it.height } ?: return null
        return all.filter { it.height == height }.maxByOrNull(bitrate)
    }

    private fun audio(tracks: List<TrackRef>, roles: Boolean, description: Boolean, bitrate: (TrackRef) -> Int): List<TrackRef> {
        val choices = PlaybackChoices.audio(tracks, roles)
        val french = choices.firstOrNull { it.kind == AudioKind.FRENCH }
        // M6+ gives its original version a plain language code.
        val original = choices.firstOrNull { it.kind == AudioKind.ORIGINAL }
            // Arte names it: « anglais (VO) », next to a German dub.
            ?: choices.firstOrNull { it.kind == AudioKind.OTHER && !it.track.describesVideo && it.track.label.orEmpty().contains("(VO)") }
            ?: choices.firstOrNull { it.kind == AudioKind.OTHER && !it.track.describesVideo }
        val described = choices.firstOrNull { it.kind == AudioKind.DESCRIPTION }?.takeIf { description }
        val kept = listOfNotNull(french, original, described).ifEmpty { choices.take(1) }
        return kept.map { choice ->
            tracks.filter {
                // Same name too: Arte's « confort audio » is another « fr ».
                it.type == TrackKind.AUDIO && it.language == choice.track.language && it.label == choice.track.label && it.speechBoost == choice.track.speechBoost &&
                    PlaybackChoices.kindOf(it, roles) == choice.kind
            }.maxByOrNull(bitrate) ?: choice.track
        }
    }

    private fun subtitles(tracks: List<TrackRef>, roles: Boolean): List<TrackRef> {
        val chosen = PlaybackChoices.subtitles(tracks, roles).filter { it.kind != SubtitleKind.OTHER }.map { it.track }
        return chosen + listOfNotNull(PlaybackChoices.forcedSubtitle(tracks, "fr"))
    }
}
