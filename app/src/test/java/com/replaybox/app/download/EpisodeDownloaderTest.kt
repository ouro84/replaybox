package com.replaybox.app.download

import androidx.media3.exoplayer.offline.Downloader
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.download.DownloadStore
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.arte.ArteHttpException
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EpisodeDownloaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "ftv::ab"
    private val steps = mutableListOf<String>()
    private lateinit var store: DownloadStore
    private var free = 10_000_000_000L
    private var onDisk = 0L
    private var resolve: suspend () -> Stream = { Stream("https://h/${steps.count { it == "resolve" }}.mpd", StreamType.DASH) }
    private var transfer: (Downloader.ProgressListener?) -> Unit = {}

    @Before fun record() {
        store = DownloadStore(File(folder.root, "d.json"))
        store.put(DownloadRecord(id, "s", "P", "E", durationSeconds = 3600, owners = listOf("foyer"), addedAt = 1, failure = DownloadFailure.SPACE))
    }

    private fun downloader() = EpisodeDownloader(
        id, store,
        free = { free },
        onDisk = { onDisk },
        resolve = { steps += "resolve"; resolve() },
        prepare = { stream, _ -> steps += "prepare"; DownloadSource(stream.manifestUrl, hls = false, tracks = listOf("0.0.1")) },
        transfer = { source ->
            steps += "transfer ${source.manifestUrl}"
            object : Downloader {
                override fun download(listener: Downloader.ProgressListener?) = transfer(listener)
                override fun cancel() { steps += "cancel" }
                override fun remove() = error("never used")
            }
        },
        clear = { steps += "clear $it" },
        now = { 77 },
    )

    @Test fun `resolves, prepares, transfers, then dates the record`() {
        downloader().download(null)
        assertThat(steps).containsExactly("resolve", "prepare", "transfer https://h/1.mpd").inOrder()
        val record = store.get(id)!!
        assertThat(record.source!!.manifestUrl).isEqualTo("https://h/1.mpd")
        assertThat(record.completedAt).isEqualTo(77)
        assertThat(record.failure).isNull()
    }

    @Test fun `a second try asks for a new address`() {
        transfer = { throw IOException("cut") }
        val downloader = downloader()
        assertThrows(IOException::class.java) { downloader.download(null) }
        assertThat(store.get(id)!!.completedAt).isNull()
        transfer = {}
        downloader.download(null)
        assertThat(store.get(id)!!.source!!.manifestUrl).isEqualTo("https://h/2.mpd")
    }

    @Test fun `no room, nothing is asked`() {
        free = 949_999_999
        assertThrows(FinalDownloadException::class.java) { downloader().download(null) }
        assertThat(steps).isEmpty()
        assertThat(store.get(id)!!.failure).isEqualTo(DownloadFailure.SPACE)
    }

    @Test fun `what is already here needs no more room`() {
        free = 600_000_000; onDisk = 400_000_000
        downloader().download(null)
        assertThat(store.get(id)!!.completedAt).isEqualTo(77)
    }

    @Test fun `the disk fills up on the way`() {
        transfer = { listener -> free = 499_999_999; listener!!.onProgress(100, 50, 50f) }
        assertThrows(FinalDownloadException::class.java) { downloader().download { _, _, _ -> } }
        assertThat(store.get(id)!!.failure).isEqualTo(DownloadFailure.SPACE)
    }

    @Test fun `a final answer is not asked twice`() {
        resolve = { throw ContentUnavailableException(ContentUnavailableException.Reason.EXPIRED) }
        assertThrows(FinalDownloadException::class.java) { downloader().download(null) }
        assertThat(store.get(id)!!.failure).isEqualTo(DownloadFailure.UNAVAILABLE)
        resolve = { throw ArteHttpException(429) }
        assertThrows(FinalDownloadException::class.java) { downloader().download(null) }
        assertThat(store.get(id)!!.failure).isEqualTo(DownloadFailure.REFUSED)
    }

    @Test fun `any other breakdown may be tried again`() {
        resolve = { throw IllegalStateException("odd answer") }
        assertThrows(IOException::class.java) { downloader().download(null) }
        assertThat(store.get(id)!!.failure).isNull()
    }

    @Test fun `cancelled while the Flux is asked`() {
        val asked = CountDownLatch(1); val over = CountDownLatch(1)
        resolve = { asked.countDown(); awaitCancellation() }
        val downloader = downloader()
        // As Media3's task does: cancel, then interrupt.
        val task = thread { runCatching { downloader.download(null) }; over.countDown() }
        assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue()
        downloader.cancel(); task.interrupt()
        assertThat(over.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(steps).containsExactly("resolve")
        assertThat(store.get(id)!!.failure).isNull()
    }

    @Test fun `cancelled during the transfer, Media3's own downloader stops`() {
        val downloader = downloader()
        transfer = { downloader.cancel() }
        assertThrows(Exception::class.java) { downloader.download(null) }
        assertThat(steps).contains("cancel")
        assertThat(store.get(id)!!.completedAt).isNull()
    }

    @Test fun `removed, whatever its record says`() {
        store.remove(id)
        downloader().remove()
        assertThat(steps).containsExactly("clear $id")
    }

    @Test fun `no record any more, nothing to download`() {
        store.remove(id)
        assertThrows(FinalDownloadException::class.java) { downloader().download(null) }
        assertThat(steps).isEmpty()
    }
}
