package com.replaybox.app.ui

/** Track kinds the Options panel reads. */
enum class TrackKind { AUDIO, TEXT, VIDEO }

/**
 * One track the player really has (decision Q10: nothing invented), free of
 * Media3 types so the choice rules stay unit-testable. [group] and [index]
 * point back into `Player.currentTracks`.
 */
data class TrackRef(
    val type: TrackKind,
    val group: Int,
    val index: Int,
    val language: String?,
    val label: String?,
    val describesVideo: Boolean = false,
    val height: Int = 0,
    /** The manifest marks captions for the hard of hearing. Read where the roles count ([PlaybackChoices.subtitles]). */
    val hearingImpaired: Boolean = false,
    /** Subtitles of what the audio leaves in another language, or on screen. Never offered. */
    val forced: Boolean = false,
    /** Audio mixed for clearer speech (Arte's « confort audio »). Never offered next to the plain track. */
    val speechBoost: Boolean = false,
)

/** Audio choices in display order (Q6). */
enum class AudioKind { FRENCH, ORIGINAL, DESCRIPTION, OTHER }

/** Subtitle choices in display order (Q7). */
enum class SubtitleKind { FRENCH, HEARING_IMPAIRED, OTHER }

data class AudioChoice(val kind: AudioKind, val track: TrackRef)

data class SubtitleChoice(val kind: SubtitleKind, val track: TrackRef)

/**
 * Rules of the Options panel (decisions Q3-Q8). France TV codes, measured on
 * seven titles: audio `fr` (main), `qaa` (original version), `qad`
 * (description); subtitles `fr` and `qsm` (hearing impaired).
 */
object PlaybackChoices {
    val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f)

    /** « 0,75× », « 1× »: French decimal comma, no trailing zero. */
    fun speedLabel(speed: Float): String {
        val format = java.text.NumberFormat.getNumberInstance(java.util.Locale.FRENCH)
        format.maximumFractionDigits = 2
        return format.format(speed.toDouble()) + "×"
    }

    /** Lowest height offered as a manual cap (Q8). */
    const val MIN_HEIGHT = 576

    private val FRENCH = Regex("^fr(a|e)?([-_].*)?$")

    private fun isFrench(language: String?) = language != null && FRENCH.matches(language.lowercase())

    /** Kind of any audio track, including one left out of [audio] by deduplication. */
    fun kindOf(track: TrackRef, roles: Boolean = false): AudioKind = audioKind(track, roles)

    /**
     * The choice to force when a Flux starts, or null when the track Media3
     * picked is already of the wanted kind (it may be a better group of that
     * kind, 5.1 or a higher bitrate, that [audio] deduplicated away).
     */
    fun audioToApply(choices: List<AudioChoice>, preferred: AudioKind?, playing: TrackRef?, roles: Boolean = false): AudioChoice? {
        val wanted = defaultAudio(choices, preferred) ?: return null
        return wanted.takeIf { playing == null || playing.speechBoost != wanted.track.speechBoost || audioKind(playing, roles) != wanted.kind }
    }

    /**
     * TF1's codes in Direct, measured on 2026-12-22: `qfr` is the audio description and `mul` the
     * original version. Replay keeps its own rule.
     */
    private fun audioKind(track: TrackRef, roles: Boolean): AudioKind {
        val language = track.language?.lowercase()
        return when {
            roles && language == "qfr" -> AudioKind.DESCRIPTION
            roles && language == "mul" && !track.describesVideo -> AudioKind.ORIGINAL
            // Arte also describes in German: never what « Audiodescription » stands for.
            roles && track.describesVideo && !isFrench(language) && frenchLanguageName(language) != null -> AudioKind.OTHER
            track.describesVideo || language == "qad" -> AudioKind.DESCRIPTION
            language == "qaa" -> AudioKind.ORIGINAL
            isFrench(language) -> AudioKind.FRENCH
            else -> AudioKind.OTHER
        }
    }

    /**
     * With [roles] (Direct, and Arte's replay) the roles count too, measured on 2026-12-21: M6 and
     * Arte have two `fr` tracks that only their role tells apart, and `qfr` is a hearing-impaired
     * code. The other replays keep the language alone.
     */
    private fun subtitleKind(track: TrackRef, roles: Boolean): SubtitleKind {
        val language = track.language?.lowercase()
        return when {
            roles && (language == "qfr" || (track.hearingImpaired && isFrench(language))) -> SubtitleKind.HEARING_IMPAIRED
            language == "qsm" -> SubtitleKind.HEARING_IMPAIRED
            isFrench(language) -> SubtitleKind.FRENCH
            else -> SubtitleKind.OTHER
        }
    }

    /**
     * One choice per kind (per language for OTHER), the first group wins. Clearer speech stays out,
     * unless it is all there is of its language and kind.
     */
    fun audio(tracks: List<TrackRef>, roles: Boolean = false): List<AudioChoice> {
        val (boosted, plain) = tracks.filter { it.type == TrackKind.AUDIO }
            .map { AudioChoice(audioKind(it, roles), it) }
            .partition { it.track.speechBoost }
        val alone = boosted.filter { boost ->
            plain.none { it.kind == boost.kind && (it.kind != AudioKind.OTHER || it.track.language == boost.track.language) }
        }
        return (plain + alone)
            .distinctBy { if (it.kind == AudioKind.OTHER) "other:${it.track.language}:${roles && it.track.describesVideo}" else it.kind.name }
            .sortedBy { it.kind.ordinal }
    }

    /** The remembered kind when this Flux has it, else Français, else the first. */
    fun defaultAudio(choices: List<AudioChoice>, preferred: AudioKind?): AudioChoice? =
        choices.firstOrNull { it.kind == preferred && preferred != AudioKind.OTHER }
            ?: choices.firstOrNull { it.kind == AudioKind.FRENCH }
            ?: choices.firstOrNull()

    /** One choice per kind; the side-loaded French track dedupes against the manifest one. */
    fun subtitles(tracks: List<TrackRef>, roles: Boolean = false): List<SubtitleChoice> =
        tracks.filter { it.type == TrackKind.TEXT && !it.forced }
            .map { SubtitleChoice(subtitleKind(it, roles), it) }
            .distinctBy { if (it.kind == SubtitleKind.OTHER) "other:${it.track.language}:${roles && it.track.hearingImpaired}" else it.kind.name }
            .sortedBy { it.kind.ordinal }

    /** The forced track that goes with an audio in [audioLanguage]: shown alone, when no subtitle is chosen. */
    fun forcedSubtitle(tracks: List<TrackRef>, audioLanguage: String?): TrackRef? =
        tracks.firstOrNull { it.type == TrackKind.TEXT && it.forced && sameLanguage(it.language, audioLanguage) }

    private fun sameLanguage(a: String?, b: String?): Boolean =
        a != null && b != null && (isFrench(a) && isFrench(b) || primary(a) == primary(b))

    private fun primary(language: String) = language.lowercase().substringBefore('-').substringBefore('_')

    /** Q7: French whenever available, then hearing impaired, then the first track. */
    fun defaultSubtitle(choices: List<SubtitleChoice>): SubtitleChoice? = choices.minByOrNull { it.kind.ordinal }

    /**
     * The choice to select when a Flux starts: nothing when the viewer left
     * subtitles off, else the remembered kind when this Flux has it, else
     * [defaultSubtitle] (the remembered kind itself is kept). A known foreign language comes last,
     * and only when the viewer asked for subtitles there ([foreign]).
     */
    fun subtitleToApply(
        choices: List<SubtitleChoice>,
        on: Boolean,
        preferred: SubtitleKind,
        foreign: Boolean = false,
    ): SubtitleChoice? =
        if (!on) null
        else choices.firstOrNull { it.kind == preferred }
            ?: defaultSubtitle(choices.filterNot(::isForeign))
            ?: if (foreign) defaultSubtitle(choices) else null

    /** Another language, and a known one. */
    fun isForeign(choice: SubtitleChoice) =
        choice.kind == SubtitleKind.OTHER && frenchLanguageName(choice.track.language) != null

    /** Manual caps: distinct heights from [MIN_HEIGHT] up, highest first. */
    fun qualities(tracks: List<TrackRef>): List<Int> =
        tracks.filter { it.type == TrackKind.VIDEO && it.height >= MIN_HEIGHT }
            .map { it.height }
            .distinct()
            .sortedDescending()

    /** The step shown as selected for [cap]: null is Auto; otherwise the largest step under the cap, or the lowest. */
    fun selectedQuality(qualities: List<Int>, cap: Int?): Int? {
        if (cap == null || qualities.isEmpty()) return null
        return qualities.filter { it <= cap }.maxOrNull() ?: qualities.min()
    }
}
