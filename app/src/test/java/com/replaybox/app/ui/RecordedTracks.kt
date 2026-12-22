package com.replaybox.app.ui

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory

/** The tracks of each broadcaster as the player gives them: recorded manifests, else SPEC « Direct ». */
internal object RecordedTracks {

    // Replay, from the recorded manifests.
    val francetv: List<TrackRef> by lazy { dash("ftv_mpd_tracks.mpd") }
    val arteDocumentary: List<TrackRef> by lazy { hls("arte_master_documentary.m3u8") }
    val arteFilm: List<TrackRef> by lazy { hls("arte_master_film.m3u8") }

    // Direct, measured on 2026-12-21 and 2026-12-22 (SPEC « Direct »).
    val france2 = refs(
        audio("fr"), audio("qaa"), audio("qad", role = C.ROLE_FLAG_DESCRIBES_VIDEO),
        text("fr", role = C.ROLE_FLAG_CAPTION),
    )
    val arteDirect = refs(
        audio("de", "German"), audio("fr"), audio("qaa"), audio("qad", role = C.ROLE_FLAG_DESCRIBES_VIDEO),
        text("de", "Allemand"), text("fr"), text("qgs", "ALL SME"), text("qsm"),
    )
    val tf1 = refs(
        audio("fr"), audio("mul", "Version originale"), audio("qfr", "Audiodescription"),
        text("fr"), text("qfr", role = C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND),
    )
    val lci = refs(
        audio("fr"),
        text("fr", role = C.ROLE_FLAG_SUBTITLE),
        // 2112: the text carries the clearer-speech role too.
        text("qfr", role = C.ROLE_FLAG_CAPTION or C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY),
    )
    val m6 = refs(
        audio("fr"), audio("qad"), audio("qaa"),
        text("fr", role = C.ROLE_FLAG_SUBTITLE), text("fr", role = C.ROLE_FLAG_CAPTION),
    )

    private fun audio(language: String, label: String? = null, role: Int = 0) =
        format(MimeTypes.AUDIO_AAC, language, label, role)

    private fun text(language: String, label: String? = null, role: Int = 0) =
        format(MimeTypes.TEXT_VTT, language, label, role)

    private fun format(mime: String, language: String, label: String?, role: Int): Format =
        Format.Builder().setSampleMimeType(mime).setLanguage(language).setLabel(label).setRoleFlags(role).build()

    fun refs(vararg formats: Format): List<TrackRef> = refs(formats.map { listOf(it) })

    private fun refs(groups: List<List<Format>>): List<TrackRef> = Tracks(
        groups.mapIndexed { i, formats ->
            Tracks.Group(TrackGroup("$i", *formats.toTypedArray()), false, IntArray(formats.size) { C.FORMAT_HANDLED }, BooleanArray(formats.size))
        },
    ).toTrackRefs()

    private fun open(name: String) = javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!

    private fun dash(name: String): List<TrackRef> = open(name).use { input ->
        val period = DashManifestParser().parse(Uri.parse("https://cdn.example/a.mpd"), input).getPeriod(0)
        refs(period.adaptationSets.map { set -> set.representations.map { it.format } })
    }

    fun master(name: String, parsers: HlsPlaylistParserFactory = SpeechBoostHlsParsers()): HlsMultivariantPlaylist = open(name).use {
        parsers.createPlaylistParser().parse(Uri.parse("https://cdn.example/a.m3u8"), it) as HlsMultivariantPlaylist
    }

    /** One group per rendition, as Media3 makes them; the sample type comes from the segments. */
    private fun hls(name: String): List<TrackRef> = master(name).let { master ->
        refs(
            listOf(master.variants.map { it.format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build() }) +
                master.audios.map { listOf(it.format.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build()) } +
                master.subtitles.map { listOf(it.format.buildUpon().setSampleMimeType(MimeTypes.TEXT_VTT).build()) },
        )
    }
}
