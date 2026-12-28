package com.replaybox.app.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.DownloadHelper
import com.replaybox.app.ui.TrackKind
import com.replaybox.app.ui.TrackRef
import com.replaybox.app.ui.rolesCount
import com.replaybox.app.ui.toTrackRefs
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Reads the manifest of a Flux and picks what to keep of it ([DownloadTracks]). */
@OptIn(UnstableApi::class)
internal class FluxPreparer(private val context: Context, private val http: DataSource.Factory) {

    /** Blocks the download's thread; Media3 reads the manifest from the main one. */
    fun prepare(stream: Stream, record: DownloadRecord): DownloadSource {
        // Protected Flux come with their persistent licence (next PR of #62).
        if (stream.licenseUrl != null) throw FinalDownloadException(DownloadFailure.REFUSED)
        val main = Handler(Looper.getMainLooper())
        val answer = CompletableFuture<DownloadSource>()
        var helper: DownloadHelper? = null
        main.post {
            try {
                helper = DownloadHelper.Factory()
                    .setDataSourceFactory(http)
                    .setRenderersFactory(DefaultRenderersFactory(context))
                    .create(MediaItem.Builder().setUri(stream.manifestUrl).setMimeType(mimeType(stream.type == StreamType.HLS)).build())
                    .also { it.prepare(callback(stream, record, answer)) }
            } catch (error: RuntimeException) {
                answer.completeExceptionally(error)
            }
        }
        try {
            return answer.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            main.post { helper?.release() }
        }
    }

    private fun callback(stream: Stream, record: DownloadRecord, answer: CompletableFuture<DownloadSource>) = object : DownloadHelper.Callback {
        override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
            try {
                answer.complete(source(stream, record, helper))
            } catch (error: Exception) {
                answer.completeExceptionally(error)
            }
        }

        override fun onPrepareError(helper: DownloadHelper, e: IOException) {
            answer.completeExceptionally(e)
        }
    }

    private fun source(stream: Stream, record: DownloadRecord, helper: DownloadHelper): DownloadSource {
        var video = false
        for (period in 0 until helper.periodCount) {
            val groups = helper.getTracks(period).groups
            fun format(track: TrackRef) = groups[track.group].getTrackFormat(track.index)
            val kept = DownloadTracks.choose(helper.getTracks(period).toTrackRefs(), rolesCount(record.episodeId), record.description) { format(it).bitrate }
            video = video || kept.any { it.type == TrackKind.VIDEO }
            helper.clearTrackSelections(period)
            // One selection per track: a single one would keep one track of each kind.
            for (track in kept) {
                val group = groups[track.group]
                val only = TrackSelectionParameters.Builder(context)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track.index))
                TYPES.filter { it != group.type }.forEach { only.setTrackTypeDisabled(it, true) }
                helper.addTrackSelection(period, only.build())
            }
        }
        // No picture this device can decode.
        if (!video) throw FinalDownloadException(DownloadFailure.UNAVAILABLE)
        val keys = helper.getDownloadRequest(record.episodeId, null).streamKeys
        // No key would mean every track of every quality.
        if (keys.isEmpty()) throw IllegalStateException("no track to keep")
        return DownloadSource(
            manifestUrl = stream.manifestUrl,
            hls = stream.type == StreamType.HLS,
            tracks = keys.map { "${it.periodIndex}.${it.groupIndex}.${it.streamIndex}" },
            subtitleUrl = stream.subtitleUrl,
            subtitleLanguage = stream.subtitleLanguage,
        )
    }

    companion object {
        private val TYPES = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT, C.TRACK_TYPE_IMAGE, C.TRACK_TYPE_METADATA)

        fun mimeType(hls: Boolean): String = if (hls) MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD
    }
}
