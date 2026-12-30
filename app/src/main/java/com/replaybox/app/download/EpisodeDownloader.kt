package com.replaybox.app.download

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Downloader
import com.replaybox.app.ui.LiveConnection
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSizes
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.download.DownloadSpace
import com.replaybox.core.download.DownloadStore
import com.replaybox.core.model.Stream
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Downloads one Épisode for Media3's queue, on a thread of its own. The queue knows its id only: a
 * signed address does not live as long as a queue, so the Flux is resolved here, when its turn comes
 * and again at each try. The bytes already on the disk are kept from one address to the next
 * (DownloadKeys).
 */
@OptIn(UnstableApi::class)
internal class EpisodeDownloader(
    private val episodeId: String,
    private val store: DownloadStore,
    private val free: () -> Long,
    private val onDisk: (String) -> Long,
    private val resolve: suspend () -> Stream,
    /** Reads the manifest, chooses the tracks, asks for the licence to keep. Blocks. */
    private val prepare: (Stream, DownloadRecord) -> DownloadSource,
    /** Media3's own downloader of the chosen tracks. */
    private val transfer: (DownloadSource) -> Downloader,
    /** Takes every byte of the Épisode off the disk. */
    private val clear: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) : Downloader {
    private val lock = Any()
    private var cancelled = false
    private var running: Downloader? = null

    /** The last answer and when it came: Media3's tries follow each other within seconds, one serves them all. */
    private var prepared: Pair<DownloadSource, Long>? = null
    private var failures = 0

    override fun download(progressListener: Downloader.ProgressListener?) {
        try {
            run(progressListener)
        } catch (error: Exception) {
            val final = DownloadFailures.of(error)
            val causes = generateSequence<Throwable>(error) { it.cause }.take(CAUSES)
            // Classes only: a message may hold a signed address.
            if (!isCancelled()) log("$episodeId: ${causes.joinToString(" < ") { it.javaClass.simpleName }}, final=$final")
            when {
                // Asked by the viewer: Media3 drops what is thrown then.
                isCancelled() || error is InterruptedException -> throw InterruptedException()
                final != null -> {
                    store.update(episodeId) { it.copy(failure = final) }
                    throw FinalDownloadException(final)
                }
                error is IOException -> throw error
                else -> throw IOException(error)
            }
        }
    }

    private fun run(listener: Downloader.ProgressListener?) {
        val record = store.get(episodeId) ?: throw FinalDownloadException(DownloadFailure.UNAVAILABLE)
        // Stopped after its last byte, before Media3 wrote it down.
        if (record.completedAt != null) return
        store.update(episodeId) { it.copy(failure = null) }
        val left = (DownloadSizes.estimate(episodeId, record.durationSeconds) ?: 0) - onDisk(episodeId)
        if (!DownloadSpace.fits(left.coerceAtLeast(0), free())) throw FinalDownloadException(DownloadFailure.SPACE)
        val source = source(record)
        // Before anything else: its licence must not be forgotten.
        store.update(episodeId) { it.copy(source = source) }
        checkActive()
        val downloader = transfer(source)
        synchronized(lock) {
            if (cancelled) throw InterruptedException()
            running = downloader
        }
        try {
            downloader.download { length, bytes, percent ->
                if (free() < DownloadSpace.KEPT_FREE) throw FinalDownloadException(DownloadFailure.SPACE)
                listener?.onProgress(length, bytes, percent)
            }
        } finally {
            synchronized(lock) { running = null }
        }
        checkActive()
        store.update(episodeId) { it.copy(completedAt = now()) }
    }

    /** One more request after a failure, no more: the rule of the Providers (SPEC « Provider Arte »). */
    private fun source(record: DownloadRecord): DownloadSource {
        prepared?.let { (source, at) -> if (now() - at in 0..FRESH_MS) return source }
        val source = try {
            val stream = runBlocking { resolve() }
            checkActive()
            prepare(stream, record)
        } catch (error: Exception) {
            // A network on its way out or back is not the Provider's answer: Media3 goes on trying.
            val counts = !isCancelled() && error !is InterruptedException && !LiveConnection.isCut(error, online = true, lost = true)
            if (counts && DownloadFailures.of(error) == null && ++failures >= REQUESTS) throw FinalDownloadException(DownloadFailure.NETWORK)
            throw error
        }
        failures = 0
        prepared = source to now()
        return source
    }

    override fun cancel() = synchronized(lock) {
        cancelled = true
        running?.cancel()
        Unit
    }

    override fun remove() {
        clear(episodeId)
        // Asked for again meanwhile: the download that ends could have dated the new record.
        store.update(episodeId) { it.copy(source = null, completedAt = null) }
    }

    private fun isCancelled() = synchronized(lock) { cancelled }

    private fun checkActive() {
        if (isCancelled()) throw InterruptedException()
    }

    private companion object {
        const val CAUSES = 6
        const val REQUESTS = 2
        const val FRESH_MS = 60_000L
    }
}
