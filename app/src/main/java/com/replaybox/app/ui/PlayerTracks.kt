package com.replaybox.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.replaybox.R

/** What [PlayerTracks] asks of the player. */
internal interface TrackSelector {
    fun select(track: TrackRef)
    fun disableSubtitles()

    /** [maxHeight] null is Auto. */
    fun capHeight(maxHeight: Int?)
}

/** [TrackSelector] over Media3's track selection parameters. */
internal class ExoTrackSelector(private val player: Player) : TrackSelector {

    override fun select(track: TrackRef) {
        val group = player.currentTracks.groups.getOrNull(track.group) ?: return
        val type = if (track.type == TrackKind.AUDIO) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        // Audio keeps every supported bitrate of the group (adaptive); text is
        // one track. Unsupported formats are never forced (a mixed AAC/EC-3
        // group would fail on a box without EC-3).
        val indices = if (type == C.TRACK_TYPE_AUDIO) {
            (0 until group.length).filter { group.isTrackSupported(it) }.ifEmpty { listOf(track.index) }
        } else {
            listOf(track.index)
        }
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, indices))
            .build()
    }

    override fun disableSubtitles() {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    override fun capHeight(maxHeight: Int?) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .apply { if (maxHeight == null) clearVideoSizeConstraints() else setMaxVideoSize(Int.MAX_VALUE, maxHeight) }
            .build()
    }
}

/**
 * Tracks and Options of one Flux (decisions Q3-Q10): every choice comes from the tracks the player
 * has. Audio, quality and subtitles (on/off and kind, PRD story 2) follow the remembered
 * preferences; subtitles start on, French first (Q7), until the viewer chooses otherwise. What the
 * viewer chooses is remembered ([store]); what the Flux starts on never is.
 */
internal class PlayerTracks(private val selector: TrackSelector, private val store: PlaybackPreferenceStore) {
    var preferences by mutableStateOf(store.load())
        private set
    var refs by mutableStateOf(emptyList<TrackRef>())
        private set
    var audioKind by mutableStateOf<AudioKind?>(null)
        private set
    var subtitleKind by mutableStateOf<SubtitleKind?>(null)
        private set
    var subtitlesOn by mutableStateOf(preferences.subtitlesOn)
        private set
    private var audioDefaulted = false
    private var textDefaulted = false

    val hasText: Boolean get() = refs.any { it.type == TrackKind.TEXT }

    /** The player's tracks changed; [playingAudio] is what plays, among all audio tracks. */
    fun onTracks(tracks: List<TrackRef>, playingAudio: TrackRef?) {
        refs = tracks
        val audio = PlaybackChoices.audio(tracks)
        if (!audioDefaulted && audio.isNotEmpty()) {
            audioDefaulted = true
            val toApply = PlaybackChoices.audioToApply(audio, preferences.audio, playingAudio)
            if (toApply != null) applyAudio(toApply) else audioKind = playingAudio?.let(PlaybackChoices::kindOf)
        }
        val text = PlaybackChoices.subtitles(tracks)
        if (!textDefaulted && text.isNotEmpty()) {
            textDefaulted = true
            applySubtitle(PlaybackChoices.subtitleToApply(text, preferences.subtitlesOn, preferences.subtitleKind))
        }
    }

    fun chooseAudio(choice: AudioChoice) {
        applyAudio(choice)
        save(preferences.withAudio(choice.kind))
    }

    /** [choice] null turns the subtitles off. */
    fun chooseSubtitle(choice: SubtitleChoice?) {
        save(preferences.withSubtitle(choice?.kind, hasText))
        applySubtitle(choice)
    }

    fun toggleSubtitles() {
        val choices = PlaybackChoices.subtitles(refs)
        chooseSubtitle(
            if (subtitlesOn) null
            else choices.firstOrNull { it.kind == subtitleKind }
                ?: PlaybackChoices.subtitleToApply(choices, true, preferences.subtitleKind),
        )
    }

    fun chooseQuality(cap: Int?) {
        selector.capHeight(cap)
        save(preferences.copy(maxHeight = cap))
    }

    fun listener(): Player.Listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            val refs = tracks.toTrackRefs()
            // Look up what plays among all audio tracks, not the deduped choices.
            onTracks(refs, refs.firstOrNull { it.type == TrackKind.AUDIO && tracks.groups[it.group].isSelected })
        }
    }

    private fun applyAudio(choice: AudioChoice) {
        selector.select(choice.track)
        audioKind = choice.kind
    }

    private fun applySubtitle(choice: SubtitleChoice?) {
        if (choice == null) {
            subtitlesOn = false
            selector.disableSubtitles()
        } else {
            subtitlesOn = true
            subtitleKind = choice.kind
            selector.select(choice.track)
        }
    }

    private fun save(changed: PlaybackPreferences) {
        preferences = changed
        store.save(changed)
    }
}

/** Media3 tracks to Media3-free [TrackRef]s; unsupported tracks are never offered (Q10). */
internal fun Tracks.toTrackRefs(): List<TrackRef> =
    groups.flatMapIndexed { groupIndex, group ->
        val kind = when (group.type) {
            C.TRACK_TYPE_AUDIO -> TrackKind.AUDIO
            C.TRACK_TYPE_TEXT -> TrackKind.TEXT
            C.TRACK_TYPE_VIDEO -> TrackKind.VIDEO
            else -> return@flatMapIndexed emptyList()
        }
        (0 until group.length).filter { group.isTrackSupported(it) }.map { index ->
            val format = group.getTrackFormat(index)
            TrackRef(
                type = kind,
                group = groupIndex,
                index = index,
                language = format.language,
                label = format.label,
                describesVideo = format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO != 0,
                height = format.height.coerceAtLeast(0),
            )
        }
    }

/** Fallback name for a language outside the France TV codes: label, else its French name. */
private fun otherName(track: TrackRef): String =
    track.label?.takeIf { it.isNotBlank() }
        ?: track.language?.let { java.util.Locale(it).getDisplayLanguage(java.util.Locale.FRENCH) }
            ?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
        ?: "?"

/** Rows of the Options panel; a row with nothing to choose is left out (Q6, Q10). */
@Composable
internal fun optionRows(
    tracks: PlayerTracks,
    speed: Float,
    style: SubtitleStyle,
    onStyle: (SubtitleStyle) -> Unit,
    onSpeed: (Float) -> Unit,
): List<OptionRow> {
    val rows = mutableListOf<OptionRow>()
    val audio = PlaybackChoices.audio(tracks.refs)
    if (audio.size >= 2) {
        rows += OptionRow(
            stringResource(R.string.options_audio),
            audio.map { choice ->
                val label = when (choice.kind) {
                    AudioKind.FRENCH -> stringResource(R.string.audio_french)
                    AudioKind.ORIGINAL -> stringResource(R.string.audio_original)
                    AudioKind.DESCRIPTION -> stringResource(R.string.audio_description)
                    AudioKind.OTHER -> otherName(choice.track)
                }
                OptionChip(label, selected = choice.kind == tracks.audioKind && choice.kind != AudioKind.OTHER) { tracks.chooseAudio(choice) }
            },
        )
    }
    val subtitles = PlaybackChoices.subtitles(tracks.refs)
    val subtitleKind = tracks.subtitleKind.takeIf { tracks.subtitlesOn }
    if (subtitles.isNotEmpty()) {
        rows += OptionRow(
            stringResource(R.string.options_subtitles),
            listOf(OptionChip(stringResource(R.string.subtitles_off), selected = subtitleKind == null) { tracks.chooseSubtitle(null) }) +
                subtitles.map { choice ->
                    val label = when (choice.kind) {
                        SubtitleKind.FRENCH -> stringResource(R.string.audio_french)
                        SubtitleKind.HEARING_IMPAIRED -> stringResource(R.string.subtitles_hearing)
                        SubtitleKind.OTHER -> otherName(choice.track)
                    }
                    OptionChip(label, selected = choice.kind == subtitleKind && choice.kind != SubtitleKind.OTHER) { tracks.chooseSubtitle(choice) }
                },
        )
        rows += OptionRow(
            stringResource(R.string.subtitle_size),
            SubtitleSize.values().map { size ->
                OptionChip(sizeLabel(size), selected = size == style.size) { onStyle(style.copy(size = size)) }
            },
        )
        rows += OptionRow(
            stringResource(R.string.subtitle_background),
            SubtitleBackground.values().map { background ->
                OptionChip(backgroundLabel(background), selected = background == style.background) {
                    onStyle(style.copy(background = background))
                }
            },
        )
    }
    val qualities = PlaybackChoices.qualities(tracks.refs)
    if (qualities.isNotEmpty()) {
        val shown = PlaybackChoices.selectedQuality(qualities, tracks.preferences.maxHeight)
        rows += OptionRow(
            stringResource(R.string.options_quality),
            listOf(OptionChip(stringResource(R.string.quality_auto), selected = shown == null) { tracks.chooseQuality(null) }) +
                qualities.map { height ->
                    OptionChip(stringResource(R.string.quality_height, height), selected = shown == height) { tracks.chooseQuality(height) }
                },
        )
    }
    rows += OptionRow(
        stringResource(R.string.options_speed),
        PlaybackChoices.SPEEDS.map { value ->
            OptionChip(PlaybackChoices.speedLabel(value), selected = value == speed) { onSpeed(value) }
        },
    )
    return rows
}
