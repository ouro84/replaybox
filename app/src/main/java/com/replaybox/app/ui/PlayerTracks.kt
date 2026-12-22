package com.replaybox.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.replaybox.R
import com.replaybox.core.model.LiveChannelId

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

/** Another language chosen in Options: no preference keeps it. */
internal class OneOffTracks {
    var audio: AudioChoice? = null
    var subtitle: SubtitleChoice? = null

    /** The button shows foreign subtitles, the only ones: never stored, and French ones still win when they come. */
    var foreignSubtitles = false
}

/**
 * The [OneOffTracks] of the Chaîne that plays: its next Flux, after a silent recovery, starts on
 * them too. Another Chaîne starts on the Profile's choices.
 */
internal class LiveOneOffs {
    private var channel: LiveChannelId? = null
    private var tracks = OneOffTracks()

    fun of(channel: LiveChannelId): OneOffTracks {
        if (channel != this.channel) {
            this.channel = channel
            tracks = OneOffTracks()
        }
        return tracks
    }
}

/**
 * Tracks and Options of one Flux (decisions Q3-Q10): every choice comes from the tracks the player
 * has. Audio, quality and subtitles (on/off and kind, PRD story 2) follow the remembered
 * preferences; subtitles start on, French first (Q7), until the viewer chooses otherwise. What the
 * viewer chooses is remembered ([store]); what the Flux starts on never is.
 *
 * [live]: in Direct a new period of the broadcast may bring other tracks, so the choices apply again
 * when the tracks change, and turning subtitles on never writes a kind the viewer did not choose.
 *
 * [roles]: the roles tell tracks of one language apart, in Direct and in Arte's replay
 * ([PlaybackChoices]).
 */
internal class PlayerTracks(
    private val selector: TrackSelector,
    private val store: PlaybackPreferenceStore,
    private val live: Boolean = false,
    private val oneOff: OneOffTracks = OneOffTracks(),
    private val roles: Boolean = live,
) {
    var preferences by mutableStateOf(store.load())
        private set
    var refs by mutableStateOf(emptyList<TrackRef>())
        private set
    private var audio by mutableStateOf<AudioChoice?>(null)

    /** The last subtitle shown, kept while they are off. */
    private var subtitle by mutableStateOf<SubtitleChoice?>(null)
    val audioKind: AudioKind? get() = audio?.kind
    val subtitleKind: SubtitleKind? get() = subtitle?.kind
    var subtitlesOn by mutableStateOf(preferences.subtitlesOn)
        private set
    private var audioDefaulted = false
    private var textDefaulted = false

    /** The forced track on screen, when no subtitle is chosen. */
    private var forced: TrackRef? = null

    /** Whether there are subtitles to choose; forced ones are not. */
    val hasText: Boolean get() = subtitles.isNotEmpty()

    /** Whether Options has a row to show, Vitesse aside. */
    val hasOptions: Boolean
        get() = hasText || audios.size >= 2 || PlaybackChoices.qualities(refs).isNotEmpty()

    /** The audio choices of this Flux. */
    val audios: List<AudioChoice> get() = PlaybackChoices.audio(refs, roles)

    /** The subtitle choices of this Flux. */
    val subtitles: List<SubtitleChoice> get() = PlaybackChoices.subtitles(refs, roles)

    /** The player's tracks changed; [playingAudio] is what plays, among all audio tracks. */
    fun onTracks(tracks: List<TrackRef>, playingAudio: TrackRef?) {
        val changed = live && tracks != refs
        refs = tracks
        val offered = audios
        if (!audioDefaulted || changed) audio = playingAudio?.let { AudioChoice(PlaybackChoices.kindOf(it, roles), it) }
        if ((!audioDefaulted || changed) && offered.isNotEmpty()) {
            audioDefaulted = true
            // What the viewer or the Profile chose, never the fallback of the tracks before.
            val chosen = oneOff.audio?.let { choice -> offered.firstOrNull { it.sameAs(choice) } }
            val toApply = if (chosen != null) {
                chosen.takeIf { playingAudio == null || playingAudio.speechBoost != it.track.speechBoost || !it.track.sameAs(playingAudio) }
            } else {
                PlaybackChoices.audioToApply(offered, preferences.audio, playingAudio, roles)
            }
            if (toApply != null) applyAudio(toApply)
        }
        val text = subtitles
        if ((!textDefaulted || changed) && tracks.any { it.type == TrackKind.TEXT }) {
            textDefaulted = true
            if (text.isEmpty()) {
                // Forced tracks only: on or off is still what the viewer chose.
                applyForced()
            } else {
                val on = preferences.subtitlesOn || oneOff.foreignSubtitles
                applySubtitle(
                    oneOffSubtitle().takeIf { on }
                        ?: PlaybackChoices.subtitleToApply(text, on, preferences.subtitleKind, oneOff.foreignSubtitles),
                )
            }
        }
    }

    fun chooseAudio(choice: AudioChoice) {
        oneOff.audio = choice.takeIf { it.kind == AudioKind.OTHER }
        applyAudio(choice)
        if ((!subtitlesOn || !hasText) && forcedTrack() != forced) applyForced()
        // Where the roles count, « Anglais (VO) » is no kind: it leaves a remembered Version originale alone.
        if (!roles || choice.kind != AudioKind.OTHER) save(preferences.withAudio(choice.kind))
    }

    /** [choice] null turns the subtitles off. */
    fun chooseSubtitle(choice: SubtitleChoice?) {
        if (choice != null) oneOff.subtitle = choice.takeIf { it.kind == SubtitleKind.OTHER }
        oneOff.foreignSubtitles = false
        save(preferences.withSubtitle(choice?.kind, hasText))
        applySubtitle(choice)
    }

    /**
     * The button and the CC key. Where the roles count, only on or off is stored: the kind shown may be
     * a fallback. Foreign subtitles that only the button brought up store nothing, shown or hidden.
     */
    fun toggleSubtitles() {
        val choices = subtitles
        val choice = if (subtitlesOn) null
        else choices.firstOrNull { isLast(it) }
            ?: PlaybackChoices.subtitleToApply(choices, true, preferences.subtitleKind, foreign = true)
        val pressed = choice ?: subtitle.takeIf { subtitlesOn }
        if (pressed != null && PlaybackChoices.isForeign(pressed) && oneOff.subtitle?.sameAs(pressed) != true) {
            oneOff.foreignSubtitles = choice != null
            applySubtitle(choice)
        } else if (live || roles) {
            oneOff.foreignSubtitles = false
            // Another choice than the language picked in Options replaces it.
            if (choice != null && oneOff.subtitle?.sameAs(choice) != true) oneOff.subtitle = null
            if (hasText) save(preferences.copy(subtitlesOn = choice != null))
            applySubtitle(choice)
        } else {
            chooseSubtitle(choice)
        }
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

    /** Whether [choice] is what plays: the check in Options. */
    fun isOn(choice: AudioChoice): Boolean = audio?.let { choice.sameAs(it) } == true

    /** Whether [choice] is on screen: the check in Options. */
    fun isOn(choice: SubtitleChoice): Boolean = subtitlesOn && isLast(choice)

    private fun isLast(choice: SubtitleChoice) = subtitle?.let { choice.sameAs(it) } == true

    private fun applyAudio(choice: AudioChoice) {
        selector.select(choice.track)
        audio = choice
    }

    /** The other language chosen in Options, among the subtitles of this Flux. */
    private fun oneOffSubtitle(): SubtitleChoice? =
        oneOff.subtitle?.let { choice -> subtitles.firstOrNull { it.sameAs(choice) } }

    private fun forcedTrack(): TrackRef? = PlaybackChoices.forcedSubtitle(refs, audio?.track?.language)

    /** No subtitle chosen: the forced track of the audio's language, if any. */
    private fun applyForced() {
        val track = forcedTrack()
        forced = track
        if (track != null) selector.select(track) else selector.disableSubtitles()
    }

    private fun applySubtitle(choice: SubtitleChoice?) {
        if (choice == null) {
            subtitlesOn = false
            applyForced()
        } else {
            subtitlesOn = true
            forced = null
            subtitle = choice
            selector.select(choice.track)
        }
    }

    private fun save(changed: PlaybackPreferences) {
        preferences = changed
        store.save(changed)
    }
}

/** Whether the roles tell the tracks of this Épisode apart: Arte's only, the other replays keep the language alone. */
internal fun rolesCount(episodeId: String): Boolean = groupOfId(episodeId) == ProviderGroups.ARTE

/** The same track in another Flux, or in another period: its place there may differ. */
private fun TrackRef.sameAs(other: TrackRef) =
    language == other.language && hearingImpaired == other.hearingImpaired && describesVideo == other.describesVideo

/** One kind is one choice; other languages are told apart by their track. */
private fun AudioChoice.sameAs(other: AudioChoice) =
    kind == other.kind && (kind != AudioKind.OTHER || track.sameAs(other.track))

private fun SubtitleChoice.sameAs(other: SubtitleChoice) =
    kind == other.kind && (kind != SubtitleKind.OTHER || track.sameAs(other.track))

private const val HEARING_ROLES = C.ROLE_FLAG_CAPTION or C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND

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
                hearingImpaired = format.roleFlags and HEARING_ROLES != 0,
                forced = format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                // On audio only: LCI's captions carry this role too.
                speechBoost = kind == TrackKind.AUDIO && format.roleFlags and C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY != 0,
            )
        }
    }

/** Rows of the Options panel; a row with nothing to choose is left out (Q6, Q10). [speed] null: no Vitesse (Direct). */
@Composable
internal fun optionRows(
    tracks: PlayerTracks,
    speed: Float?,
    style: SubtitleStyle,
    onStyle: (SubtitleStyle) -> Unit,
    onSpeed: (Float) -> Unit,
): List<OptionRow> {
    val rows = mutableListOf<OptionRow>()
    val resources = LocalContext.current.resources
    val audio = tracks.audios
    val audioNames = otherNames(audio.filter { it.kind == AudioKind.OTHER }.map { it.track }, resources)
    if (audio.size >= 2) {
        rows += OptionRow(
            stringResource(R.string.options_audio),
            audio.map { choice ->
                val label = when (choice.kind) {
                    AudioKind.FRENCH -> stringResource(R.string.audio_french)
                    AudioKind.ORIGINAL -> stringResource(R.string.audio_original)
                    AudioKind.DESCRIPTION -> stringResource(R.string.audio_description)
                    AudioKind.OTHER -> audioNames.getValue(choice.track)
                }
                OptionChip(label, selected = tracks.isOn(choice)) { tracks.chooseAudio(choice) }
            },
        )
    }
    val subtitles = tracks.subtitles
    val subtitleNames = otherNames(subtitles.filter { it.kind == SubtitleKind.OTHER }.map { it.track }, resources)
    val subtitleKind = tracks.subtitleKind.takeIf { tracks.subtitlesOn }
    if (subtitles.isNotEmpty()) {
        rows += OptionRow(
            stringResource(R.string.options_subtitles),
            listOf(OptionChip(stringResource(R.string.subtitles_off), selected = subtitleKind == null) { tracks.chooseSubtitle(null) }) +
                subtitles.map { choice ->
                    val label = when (choice.kind) {
                        SubtitleKind.FRENCH -> stringResource(R.string.audio_french)
                        SubtitleKind.HEARING_IMPAIRED -> stringResource(R.string.subtitles_hearing)
                        SubtitleKind.OTHER -> subtitleNames.getValue(choice.track)
                    }
                    OptionChip(label, selected = tracks.isOn(choice)) { tracks.chooseSubtitle(choice) }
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
    if (speed != null) rows += OptionRow(
        stringResource(R.string.options_speed),
        PlaybackChoices.SPEEDS.map { value ->
            OptionChip(PlaybackChoices.speedLabel(value), selected = value == speed) { onSpeed(value) }
        },
    )
    return rows
}
