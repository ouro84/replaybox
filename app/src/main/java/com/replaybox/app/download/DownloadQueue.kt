package com.replaybox.app.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.Downloader
import com.replaybox.core.download.DownloadKeys
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.download.DownloadStore
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Stream
import com.replaybox.provider.tf1.Tf1Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** How far an Épisode is in the queue: a `Download.STATE_*` and, while it downloads, its percentage. */
internal data class QueueState(val state: Int, val percent: Int)

/** The queue behind [Downloads]; it knows ids only. */
internal interface DownloadQueue {
    /** Null until the queue left by the last process is read. */
    val states: StateFlow<Map<String, QueueState>?>

    /** At the end of the queue; one that failed goes back in it. */
    fun add(episodeId: String)
    fun remove(episodeId: String)

    /** Goes on with what is left. The app must be visible. */
    fun start()
}

/**
 * Media3's queue, one Épisode at a time while there is a network, and the files. Phone and tablet only:
 * nothing here is built on the box. To be used from the main thread.
 */
@OptIn(UnstableApi::class)
internal class MediaDownloadQueue(
    private val context: Context,
    private val store: DownloadStore,
    private val scope: CoroutineScope,
    private val resolve: suspend (EpisodeId) -> Stream,
) : DownloadQueue {
    private val folder = File(context.filesDir, FOLDER)
    private val database = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(folder, NoOpCacheEvictor(), database)
    private val http: DataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent(Tf1Http.BROWSER_UA)
        .setAllowCrossProtocolRedirects(true)
    private val preparer = FluxPreparer(context, http)
    private val segments = Executors.newFixedThreadPool(SEGMENTS)
    private var ticking: Job? = null

    override val states = MutableStateFlow<Map<String, QueueState>?>(null)

    val manager: DownloadManager = DownloadManager(context, DefaultDownloadIndex(database)) { request -> downloader(request.id) }.apply {
        maxParallelDownloads = 1
        addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                states.value = states.value.orEmpty() + (download.request.id to stateOf(download))
                if (download.state == Download.STATE_DOWNLOADING) tick()
            }

            override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
                states.value = states.value.orEmpty() - download.request.id
                // « Annuler » on the notification goes straight to Media3.
                store.remove(download.request.id)
            }
        })
    }

    init {
        scope.launch {
            val known = withContext(Dispatchers.IO) {
                buildMap {
                    manager.downloadIndex.getDownloads().use { while (it.moveToNext()) put(it.download.request.id, stateOf(it.download)) }
                }
            }
            // What changed meanwhile is newer.
            states.value = known + states.value.orEmpty()
        }
    }

    override fun add(episodeId: String) {
        // The address is a name only: EpisodeDownloader resolves the real one.
        val request = DownloadRequest.Builder(episodeId, Uri.fromParts("replaybox", episodeId, null)).build()
        runCatching { DownloadService.sendAddDownload(context, EpisodeDownloadService::class.java, request, /* foreground = */ false) }
    }

    override fun remove(episodeId: String) {
        runCatching { DownloadService.sendRemoveDownload(context, EpisodeDownloadService::class.java, episodeId, /* foreground = */ false) }
    }

    override fun start() {
        runCatching { DownloadService.start(context, EpisodeDownloadService::class.java) }
    }

    /** Media3 announces the states, not the percentage. */
    private fun tick() {
        if (ticking?.isActive == true) return
        ticking = scope.launch {
            while (true) {
                delay(TICK_MS)
                val running = manager.currentDownloads.filter { it.state == Download.STATE_DOWNLOADING }
                if (running.isEmpty()) return@launch
                states.value = states.value.orEmpty() + running.map { it.request.id to stateOf(it) }
            }
        }
    }

    private fun stateOf(download: Download) = QueueState(download.state, download.percentDownloaded.coerceIn(0f, 100f).toInt())

    private fun downloader(episodeId: String): Downloader = EpisodeDownloader(
        episodeId,
        store,
        free = { context.filesDir.usableSpace },
        onDisk = { id -> cache.keys.filter { DownloadKeys.belongsTo(it, id) }.sumOf { cache.getCachedBytes(it, 0, C.LENGTH_UNSET.toLong()) } },
        resolve = { resolve(EpisodeId(episodeId)) },
        prepare = preparer::prepare,
        transfer = { source -> transfer(episodeId, source) },
        clear = { id -> cache.keys.filter { DownloadKeys.belongsTo(it, id) }.forEach(cache::removeResource) },
    )

    private fun transfer(episodeId: String, source: DownloadSource): Downloader {
        val files = files(episodeId).setUpstreamDataSourceFactory(http)
        val video = DefaultDownloaderFactory(files, segments).createDownloader(
            DownloadRequest.Builder(episodeId, Uri.parse(source.manifestUrl))
                .setMimeType(FluxPreparer.mimeType(source.hls))
                .setStreamKeys(source.tracks.map(::streamKey))
                .build(),
        )
        val subtitles = source.subtitleUrl ?: return video
        return object : Downloader by video {
            override fun download(progressListener: Downloader.ProgressListener?) {
                try {
                    CacheWriter(files.createDataSource(), DataSpec(Uri.parse(subtitles)), null, null).cache()
                } catch (_: HttpDataSource.InvalidResponseCodeException) {
                    // The Épisode is worth keeping without them.
                }
                video.download(progressListener)
            }
        }
    }

    /** The files of one Épisode, without any network until an upstream is given. */
    fun files(episodeId: String): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setCacheKeyFactory { spec -> DownloadKeys.of(episodeId, spec.key ?: spec.uri.toString()) }

    companion object {
        /** In the app's private files. */
        const val FOLDER = "downloads"
        private const val SEGMENTS = 4
        private const val TICK_MS = 1_000L

        fun streamKey(text: String): StreamKey = text.split('.').map(String::toInt).let { (period, group, stream) -> StreamKey(period, group, stream) }
    }
}
