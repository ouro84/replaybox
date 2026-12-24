package com.replaybox.app.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.InputStream

/**
 * Media3's HLS parsers, plus the one characteristic it drops (1.9.5): `enhances-speech-intelligibility`
 * (Arte's « confort audio ») becomes the role Media3 already gives it in DASH. Without it that audio
 * looks like any other French one.
 */
@OptIn(UnstableApi::class)
internal class SpeechBoostHlsParsers : HlsPlaylistParserFactory {
    private val media3 = DefaultHlsPlaylistParserFactory()

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> {
        val parser = media3.createPlaylistParser()
        return object : ParsingLoadable.Parser<HlsPlaylist> {
            override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
                val playlist = parser.parse(uri, inputStream)
                return if (playlist is HlsMultivariantPlaylist) withSpeechBoost(playlist) else playlist
            }
        }
    }

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> = media3.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist)

    private fun withSpeechBoost(master: HlsMultivariantPlaylist): HlsMultivariantPlaylist {
        // A rendition's name is unique in its group (RFC 8216, 4.3.4.1.1).
        val boosted = master.tags
            .filter { it.startsWith("#EXT-X-MEDIA:") && CHARACTERISTIC in it }
            .map { attribute(GROUP, it) to attribute(NAME, it) }
        if (boosted.isEmpty()) return master
        val audios = master.audios.map { audio ->
            if ((audio.groupId to audio.name) !in boosted) return@map audio
            val roles = audio.format.roleFlags or C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY
            HlsMultivariantPlaylist.Rendition(audio.url, audio.format.buildUpon().setRoleFlags(roles).build(), audio.groupId, audio.name)
        }
        return HlsMultivariantPlaylist(
            master.baseUri,
            master.tags,
            master.variants,
            master.videos,
            audios,
            master.subtitles,
            master.closedCaptions,
            master.muxedAudioFormat,
            master.muxedCaptionFormats,
            master.hasIndependentSegments,
            master.variableDefinitions,
            master.sessionKeyDrmInitData,
        )
    }

    private fun attribute(pattern: Regex, tag: String): String? = pattern.find(tag)?.groupValues?.get(1)

    private companion object {
        const val CHARACTERISTIC = "public.accessibility.enhances-speech-intelligibility"
        val GROUP = Regex("[:,]GROUP-ID=\"([^\"]*)\"")
        val NAME = Regex("[:,]NAME=\"([^\"]*)\"")
    }
}
