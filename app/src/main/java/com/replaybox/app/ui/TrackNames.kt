package com.replaybox.app.ui

import android.content.res.Resources
import com.replaybox.R
import java.util.Locale

/** France TV's code for Arte's German subtitles for the hard of hearing (« ALL SME », SPEC « Direct »). */
private const val GERMAN_HEARING = "qgs"

/** ISO codes that name no language; ICU still has a French word for « mul », which TF1 uses for the original version. */
private val NOT_A_LANGUAGE = setOf("mul", "und", "mis", "zxx")

/** `qaa` to `qtz`, free for each broadcaster to use as it likes. */
private val PRIVATE_CODE = Regex("^q[a-t][a-z]$")

/** « Allemand » for `de`; null when [code] names no known language. */
internal fun frenchLanguageName(code: String?): String? {
    if (code == null) return null
    val tag = if (code.lowercase() == GERMAN_HEARING) "de" else code.replace('_', '-')
    val language = Locale.forLanguageTag(tag).language
    if (language.isEmpty() || language in NOT_A_LANGUAGE || PRIVATE_CODE.matches(language)) return null
    return Locale(language).getDisplayLanguage(Locale.FRENCH)
        .takeIf { it.isNotBlank() && it != language }
        ?.replaceFirstChar { it.uppercase() }
}

/** The language in French when it is known, else the playlist's own label, else the code. */
internal fun otherName(track: TrackRef): String =
    frenchLanguageName(track.language)
        ?: track.label?.takeIf { it.isNotBlank() }
        ?: track.language?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
        ?: "?"

/**
 * Names of the tracks that are no kind of their own (DESIGN.md « Options panel »): [otherName], then
 * in brackets what sets the track apart. Two tracks never read the same.
 */
internal fun otherNames(tracks: List<TrackRef>, resources: Resources): Map<TrackRef, String> {
    val seen = mutableMapOf<String, Int>()
    return tracks.associateWith { track ->
        val name = qualifiedName(track, resources)
        val count = (seen[name] ?: 0) + 1
        seen[name] = count
        if (count == 1) name else "$name $count"
    }
}

private fun qualifiedName(track: TrackRef, resources: Resources): String {
    val name = otherName(track)
    if (frenchLanguageName(track.language) == null) return name
    if (track.hearingImpaired || track.language?.lowercase() == GERMAN_HEARING) return resources.getString(R.string.track_hearing, name)
    if (track.describesVideo) return resources.getString(R.string.track_description, name)
    // « anglais (VO) »: a label that names the language in French says the rest in French too.
    val label = track.label.orEmpty()
    val detail = label.substringAfter('(', "").substringBeforeLast(')', "").trim()
    val named = label.substringBefore('(').trim().equals(name, ignoreCase = true)
    return if (named && detail.isNotEmpty()) resources.getString(R.string.track_detail, name, detail) else name
}
