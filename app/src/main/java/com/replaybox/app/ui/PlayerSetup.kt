package com.replaybox.app.ui

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType

/** Builds the ExoPlayer of a Flux, replay or Direct: not prepared yet, on the remembered choices. */
internal object PlayerSetup {

    /**
     * [configure] completes the MediaItem (the Direct's live offset). [liveClock], Direct only, dates
     * the DASH manifests that give no time ([LiveDashManifestParser]).
     */
    fun build(
        context: Context,
        stream: Stream,
        mobile: Boolean,
        preferences: PlaybackPreferences,
        liveClock: (() -> Long)? = null,
        configure: MediaItem.Builder.() -> Unit = {},
    ): ExoPlayer = ExoPlayer.Builder(context)
        .apply {
            // JSON-wrapped licence (M6+ drmtoday): own DRM session manager. Raw licences
            // (TF1) keep the default path driven by the MediaItem DrmConfiguration.
            if (stream.licenseUrl != null && stream.licenseResponseField != null) {
                setMediaSourceFactory(
                    jsonLicenseMediaSourceFactory(context, stream.licenseUrl, stream.licenseHeaders, stream.licenseResponseField),
                )
            } else if (liveClock != null && stream.type == StreamType.DASH) {
                // M6+ stays above: its manifests carry an UTCTiming (SPEC « Direct M6+ »).
                setMediaSourceFactory(
                    DashMediaSource.Factory(DefaultDataSource.Factory(context)).setManifestParser(LiveDashManifestParser(liveClock)),
                )
            }
        }
        .setSeekBackIncrementMs(SEEK_MS)
        .setSeekForwardIncrementMs(SEEK_MS)
        // Audio focus (a call, another player) pauses playback; unplugged headphones too,
        // on mobile only (PlayerAudio.pausesWhenNoisy).
        .setAudioAttributes(PlayerAudio.attributes, /* handleAudioFocus = */ true)
        .setHandleAudioBecomingNoisy(PlayerAudio.pausesWhenNoisy(mobile))
        .build()
        .apply {
            setMediaItem(mediaItem(stream).apply(configure).build())
            // Remembered quality cap (Q3, Q8): a ceiling, Auto below it. Subtitles stored
            // off start disabled, so no default text track flashes a cue before the stored
            // choice applies (PlaybackPreferences.startParameters).
            trackSelectionParameters = preferences.startParameters(trackSelectionParameters)
        }

    private fun mediaItem(stream: Stream): MediaItem.Builder {
        val builder = MediaItem.Builder().setUri(stream.manifestUrl).setMimeType(
            when (stream.type) {
                StreamType.DASH -> MimeTypes.APPLICATION_MPD
                StreamType.HLS -> MimeTypes.APPLICATION_M3U8
            },
        )
        if (stream.licenseUrl != null) {
            builder.setDrmConfiguration(
                MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                    .setLicenseUri(stream.licenseUrl)
                    .setLicenseRequestHeaders(stream.licenseHeaders)
                    .build(),
            )
        }
        // France TV strips text tracks from the manifest itself (SPEC):
        // captions are side-loaded from meta.subtitles (WebVTT).
        if (stream.subtitleUrl != null) {
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(stream.subtitleUrl))
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLanguage(stream.subtitleLanguage)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        return builder
    }

    /** One −10 s / +10 s step. */
    const val SEEK_MS = 10_000L
}
