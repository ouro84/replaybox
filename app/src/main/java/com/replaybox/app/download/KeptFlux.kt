package com.replaybox.app.download

import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.replaybox.app.ui.SpeechBoostHlsParsers
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType

/** A Téléchargement as the player reads it: [files] only, never the network. */
@OptIn(UnstableApi::class)
internal class KeptFlux(val source: DownloadSource, private val files: DataSource.Factory) {
    /** Its address is only the name of the stored manifest. */
    val stream = Stream(
        manifestUrl = source.manifestUrl,
        type = if (source.hls) StreamType.HLS else StreamType.DASH,
        subtitleUrl = source.subtitleUrl,
        subtitleLanguage = source.subtitleLanguage,
    )

    /** The parsers of the player's own HLS, unless subtitles come apart (only Media3's factory adds them). */
    fun mediaSourceFactory(): MediaSource.Factory =
        if (source.hls && source.subtitleUrl == null) HlsMediaSource.Factory(files).setPlaylistParserFactory(SpeechBoostHlsParsers())
        else DefaultMediaSourceFactory(files)

    fun configure(item: MediaItem.Builder) {
        item.setStreamKeys(source.tracks.map(MediaDownloadQueue::streamKey))
        // Without it a protected file plays on with neither picture nor error.
        source.licence?.let { keys ->
            item.setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setKeySetId(Base64.decode(keys, Base64.NO_WRAP)).build())
        }
    }
}
