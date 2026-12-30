package com.replaybox.app.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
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
import com.replaybox.app.ui.widevineSessions
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Reads the manifest of a Flux, picks what to keep of it ([DownloadTracks]) and asks for the licence to keep. */
@OptIn(UnstableApi::class)
internal class FluxPreparer(private val context: Context, private val http: DataSource.Factory, private val licences: OfflineLicences) {

    /** Blocks the download's thread; Media3 reads the manifest from the main one. */
    fun prepare(stream: Stream, record: DownloadRecord): DownloadSource {
        val (source, protected) = open(stream.manifestUrl, stream.type == StreamType.HLS, http, stream) { helper ->
            choose(stream, record, helper)
        }
        if (stream.licenseUrl == null) return source
        // Without it the file would play with neither picture nor error.
        val licence = licences.fetch(stream, protected ?: throw IllegalStateException("protected Flux without drmInitData"))
        return source.copy(licence = licence.keys, licenceEndsAt = licence.endsAt)
    }

    /**
     * Another licence for the file made from [source], as the Provider answers today with [stream].
     * [files] reads the stored manifest: the keys asked for are those of the file. Blocks.
     */
    fun renew(stream: Stream, source: DownloadSource, files: DataSource.Factory): KeptLicence {
        if (stream.licenseUrl == null) throw IllegalStateException("no longer a protected Flux")
        val protected = open(source.manifestUrl, source.hls, files, stream) { helper ->
            (0 until helper.periodCount).flatMap { helper.getTracks(it).groups }
                .filter { it.type == C.TRACK_TYPE_VIDEO }
                .flatMap { group -> (0 until group.length).map(group::getTrackFormat) }
                .filter { it.drmInitData != null }
                .let { all -> all.filter { it.height <= DownloadTracks.MAX_HEIGHT }.maxByOrNull { it.height } ?: all.firstOrNull() }
        }
        return licences.fetch(stream, protected ?: throw IllegalStateException("stored manifest without drmInitData"))
    }

    private fun <T> open(manifestUrl: String, hls: Boolean, data: DataSource.Factory, stream: Stream, read: (DownloadHelper) -> T): T {
        val main = Handler(Looper.getMainLooper())
        val answer = CompletableFuture<T>()
        var helper: DownloadHelper? = null
        main.post {
            try {
                val item = MediaItem.Builder().setUri(manifestUrl).setMimeType(mimeType(hls))
                val factory = DownloadHelper.Factory().setDataSourceFactory(data).setRenderersFactory(DefaultRenderersFactory(context))
                if (stream.licenseUrl != null) {
                    item.setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
                    factory.setDrmSessionManager(widevineSessions(stream))
                }
                helper = factory.create(item.build()).also { it.prepare(callback(answer, read)) }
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

    private fun <T> callback(answer: CompletableFuture<T>, read: (DownloadHelper) -> T) = object : DownloadHelper.Callback {
        override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
            try {
                answer.complete(read(helper))
            } catch (error: Exception) {
                answer.completeExceptionally(error)
            }
        }

        override fun onPrepareError(helper: DownloadHelper, e: IOException) {
            answer.completeExceptionally(e)
        }
    }

    /** What to keep, and a protected picture of it to ask its licence with. */
    private fun choose(stream: Stream, record: DownloadRecord, helper: DownloadHelper): Pair<DownloadSource, Format?> {
        val pictures = mutableListOf<Format>()
        for (period in 0 until helper.periodCount) {
            val groups = helper.getTracks(period).groups
            fun format(track: TrackRef) = groups[track.group].getTrackFormat(track.index)
            val kept = DownloadTracks.choose(helper.getTracks(period).toTrackRefs(), rolesCount(record.episodeId), record.description) { format(it).bitrate }
            kept.filter { it.type == TrackKind.VIDEO }.mapTo(pictures, ::format)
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
        if (pictures.isEmpty()) throw FinalDownloadException(DownloadFailure.UNAVAILABLE)
        val keys = helper.getDownloadRequest(record.episodeId, null).streamKeys
        // No key would mean every track of every quality.
        if (keys.isEmpty()) throw IllegalStateException("no track to keep")
        val source = DownloadSource(
            manifestUrl = stream.manifestUrl,
            hls = stream.type == StreamType.HLS,
            tracks = keys.map { "${it.periodIndex}.${it.groupIndex}.${it.streamIndex}" },
            subtitleUrl = stream.subtitleUrl,
            subtitleLanguage = stream.subtitleLanguage,
        )
        return source to pictures.firstOrNull { it.drmInitData != null }
    }

    companion object {
        private val TYPES = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT, C.TRACK_TYPE_IMAGE, C.TRACK_TYPE_METADATA)

        fun mimeType(hls: Boolean): String = if (hls) MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD
    }
}
