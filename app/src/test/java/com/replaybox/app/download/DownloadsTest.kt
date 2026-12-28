package com.replaybox.app.download

import androidx.media3.exoplayer.offline.Download
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.download.DownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadsTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { DownloadStore(File(folder.root, "d.json")) }
    private val asked = mutableListOf<String>()
    private val queue = object : DownloadQueue {
        override val states = MutableStateFlow<Map<String, QueueState>?>(emptyMap())
        override fun add(episodeId: String) { asked += "add $episodeId" }
        override fun remove(episodeId: String) { asked += "remove $episodeId" }
        override fun start() { asked += "start" }
    }
    private var free = 10_000_000_000L
    private var lend: () -> KeptLicence = { KeptLicence("new", 90) }
    private val downloads by lazy { Downloads(store, queue, CoroutineScope(Dispatchers.Unconfined), now = { 42 }, renew = { asked += "renew ${it.episodeId}"; lend() }) { free } }

    /** One hour of France TV: 450 MB. */
    private fun episode(id: String) = DownloadRecord("ftv::$id", "s", "P", id, durationSeconds = 3600, owners = emptyList(), addedAt = 1)
    private fun status(id: String) = runBlocking { downloads.items.first().first { it.record.episodeId == "ftv::$id" }.status }

    @Test fun `a Saison goes to the queue in its order`() {
        assertThat(downloads.add("foyer", listOf(episode("a"), episode("b")))).isEqualTo(AddResult.Added)
        assertThat(asked).containsExactly("add ftv::a", "add ftv::b").inOrder()
        assertThat(store.get("ftv::a")!!.owners).containsExactly("foyer")
        assertThat(store.get("ftv::a")!!.addedAt).isEqualTo(42)
    }

    @Test fun `half downloaded, half the room is promised`() {
        downloads.add("foyer", listOf(episode("a")))
        // 225 MB left for « a », 450 for « b », 500 kept free.
        free = 1_175_000_000
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_DOWNLOADING, 49))
        assertThat(downloads.add("foyer", listOf(episode("b")))).isInstanceOf(AddResult.NoRoom::class.java)
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_DOWNLOADING, 50))
        assertThat(downloads.add("foyer", listOf(episode("b")))).isEqualTo(AddResult.Added)
    }

    @Test fun `the refusal tells the queue's part apart from the free space`() {
        downloads.add("foyer", listOf(episode("a")))
        free = 1_000_000_000
        assertThat(downloads.add("foyer", listOf(episode("b")))).isEqualTo(AddResult.NoRoom(450_000_000, 1_000_000_000, promised = 450_000_000))
    }

    @Test fun `asked by another Profile, one that failed is tried again, room permitting`() {
        downloads.add("foyer", listOf(episode("a")))
        store.update("ftv::a") { it.copy(failure = DownloadFailure.NETWORK) }
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_FAILED, 0))
        asked.clear()
        free = 900_000_000
        assertThat(downloads.add("lea", listOf(episode("a")))).isEqualTo(AddResult.NoRoom(450_000_000, 900_000_000))
        assertThat(asked).isEmpty()
        free = 950_000_000
        assertThat(downloads.add("lea", listOf(episode("a")))).isEqualTo(AddResult.Added)
        assertThat(asked).containsExactly("add ftv::a")
        assertThat(store.get("ftv::a")!!.failure).isNull()
        assertThat(store.get("ftv::a")!!.owners).containsExactly("foyer", "lea").inOrder()
    }

    @Test fun `one that failed promises nothing`() {
        downloads.add("foyer", listOf(episode("a")))
        free = 950_000_000
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_FAILED, 10))
        assertThat(downloads.add("foyer", listOf(episode("b")))).isEqualTo(AddResult.Added)
    }

    @Test fun `a second Profile downloads nothing again`() {
        downloads.add("foyer", listOf(episode("a")))
        free = 0
        assertThat(downloads.add("lea", listOf(episode("a")))).isEqualTo(AddResult.Added)
        downloads.add("lea", listOf(episode("a")))
        assertThat(asked).containsExactly("add ftv::a")
        assertThat(store.get("ftv::a")!!.owners).containsExactly("foyer", "lea").inOrder()
    }

    @Test fun `the file goes with its last owner`() {
        downloads.add("foyer", listOf(episode("a"))); downloads.add("lea", listOf(episode("a")))
        downloads.remove("foyer", "ftv::a")
        assertThat(asked).containsExactly("add ftv::a")
        downloads.remove("lea", "ftv::a")
        assertThat(asked.last()).isEqualTo("remove ftv::a")
        assertThat(store.records.value).isEmpty()
    }

    @Test fun `no room for all of them, none is added`() {
        free = 1_399_999_999
        assertThat(downloads.add("foyer", listOf(episode("a"), episode("b")))).isEqualTo(AddResult.NoRoom(900_000_000, 1_399_999_999))
        assertThat(asked).isEmpty()
        assertThat(store.records.value).isEmpty()
    }

    @Test fun `the queue's own needs are counted, not what is already here`() {
        downloads.add("foyer", listOf(episode("a")))
        free = 1_000_000_000
        assertThat(downloads.add("foyer", listOf(episode("b")))).isInstanceOf(AddResult.NoRoom::class.java)
        store.update("ftv::a") { it.copy(completedAt = 5) }
        assertThat(downloads.add("foyer", listOf(episode("b")))).isEqualTo(AddResult.Added)
    }

    @Test fun `where each one is`() {
        downloads.add("foyer", listOf(episode("a")))
        assertThat(status("a")).isEqualTo(DownloadStatus.Waiting)
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_DOWNLOADING, 45))
        assertThat(status("a")).isEqualTo(DownloadStatus.Running(45))
        queue.states.value = mapOf("ftv::a" to QueueState(Download.STATE_FAILED, 45))
        assertThat(status("a")).isEqualTo(DownloadStatus.Failed(DownloadFailure.NETWORK))
        store.update("ftv::a") { it.copy(failure = DownloadFailure.SPACE) }
        assertThat(status("a")).isEqualTo(DownloadStatus.Failed(DownloadFailure.SPACE))
        store.update("ftv::a") { it.copy(completedAt = 5, failure = null) }
        assertThat(status("a")).isEqualTo(DownloadStatus.Ready)
    }

    private fun protected(id: String, end: Long?) = episode(id).copy(
        owners = listOf("foyer"), completedAt = 1,
        source = DownloadSource("https://h/m.mpd", false, listOf("0.0.0"), licence = "old", licenceEndsAt = end),
    )

    @Test fun `the licences that end soon are asked again, the others left alone`() = runBlocking {
        store.put(protected("soon", 43)); store.put(protected("later", 42 + 12 * 3_600_000L)); store.put(protected("never", null))
        store.put(episode("clear").copy(owners = listOf("foyer"), completedAt = 1))
        downloads.renewLicences()
        assertThat(asked).containsExactly("renew ftv::soon")
        assertThat(store.get("ftv::soon")!!.source!!.licence).isEqualTo("new")
        assertThat(store.get("ftv::soon")!!.source!!.licenceEndsAt).isEqualTo(90)
    }

    @Test fun `no new licence, the file and its old one stay`() = runBlocking {
        store.put(protected("a", 43))
        lend = { throw java.io.IOException("cut") }
        assertThat(downloads.renewLicence("ftv::a")).isFalse()
        assertThat(store.get("ftv::a")!!.source!!.licence).isEqualTo("old")
        assertThat(store.get("ftv::a")!!.failure).isNull()
        lend = { throw FinalDownloadException(DownloadFailure.REFUSED) }
        downloads.renewLicence("ftv::a")
        assertThat(store.get("ftv::a")!!.failure).isEqualTo(DownloadFailure.REFUSED)
        assertThat(status("a")).isEqualTo(DownloadStatus.Ready)
        // Refused once, not asked at each opening.
        asked.clear(); downloads.renewLicences()
        assertThat(asked).isEmpty()
    }

    @Test fun `what plays from its file`() = runBlocking {
        store.put(episode("half").copy(owners = listOf("foyer")))
        store.put(episode("clear").copy(owners = listOf("foyer"), completedAt = 1, source = DownloadSource("https://h/m.mpd", false, listOf("0.0.0"))))
        store.put(protected("fresh", 42 + 24 * 3_600_000L)); store.put(protected("soon", 43))
        assertThat(downloads.toPlay("ftv::half")).isNull()
        assertThat(downloads.toPlay("ftv::unknown")).isNull()
        assertThat(downloads.toPlay("ftv::clear")).isNotNull()
        assertThat(downloads.toPlay("ftv::fresh")!!.source!!.licence).isEqualTo("old")
        assertThat(asked).isEmpty()
        assertThat(downloads.toPlay("ftv::soon")!!.source!!.licence).isEqualTo("new")
    }

    @Test fun `without a network, the old licence serves until its end`() = runBlocking {
        lend = { throw java.io.IOException("cut") }
        store.put(protected("soon", 43)); store.put(protected("over", 42))
        assertThat(downloads.toPlay("ftv::soon")).isNotNull()
        assertThat(downloads.toPlay("ftv::over")).isNull()
    }

    @Test fun `a second owner is dated from its own request`() {
        store.put(episode("a").copy(owners = listOf("foyer"), addedAt = 5))
        downloads.add("lea", listOf(episode("a")))
        assertThat(store.get("ftv::a")!!.askedAt("foyer")).isEqualTo(5)
        assertThat(store.get("ftv::a")!!.askedAt("lea")).isEqualTo(42)
    }

    @Test fun `tried again`() {
        downloads.add("foyer", listOf(episode("a")))
        store.update("ftv::a") { it.copy(failure = DownloadFailure.UNAVAILABLE) }
        downloads.retry("ftv::a"); downloads.retry("ftv::gone")
        assertThat(asked).containsExactly("add ftv::a", "add ftv::a")
        assertThat(store.get("ftv::a")!!.failure).isNull()
    }

    @Test fun `nothing left, no service`() {
        store.put(episode("failed").copy(owners = listOf("foyer")))
        store.put(episode("done").copy(owners = listOf("foyer"), completedAt = 5))
        queue.states.value = mapOf("ftv::failed" to QueueState(Download.STATE_FAILED, 10), "ftv::done" to QueueState(Download.STATE_COMPLETED, 100), "ftv::leaving" to QueueState(Download.STATE_REMOVING, 0))
        downloads.resumeUnfinished()
        assertThat(asked).isEmpty()
    }

    @Test fun `the next process goes on, and repairs what was cut`() {
        store.put(episode("queued").copy(owners = listOf("foyer")))
        store.put(episode("lost").copy(owners = listOf("foyer")))
        store.put(episode("undated").copy(owners = listOf("foyer")))
        queue.states.value = null
        downloads.resumeUnfinished()
        assertThat(asked).isEmpty()
        queue.states.value = mapOf(
            "ftv::queued" to QueueState(Download.STATE_QUEUED, 0),
            "ftv::undated" to QueueState(Download.STATE_COMPLETED, 100),
            "ftv::orphan" to QueueState(Download.STATE_COMPLETED, 100),
        )
        assertThat(asked).containsExactly("add ftv::lost", "add ftv::undated", "remove ftv::orphan", "start").inOrder()
    }

    @Test fun `an Episode its Provider refused is remembered once its row is gone`() {
        downloads.add("foyer", listOf(episode("a"), episode("b")))
        store.update("ftv::a") { it.copy(failure = DownloadFailure.REFUSED) }
        // Already while the row is there: another Profile is not offered it.
        assertThat(downloads.refused("ftv::a")).isTrue()
        downloads.remove("foyer", "ftv::a")
        downloads.remove("foyer", "ftv::b")
        val again = DownloadStore(File(folder.root, "d.json"))
        assertThat(listOf("ftv::a", "ftv::b").map(again::isRefused)).containsExactly(true, false).inOrder()
        assertThat(again.records.value).isEmpty()
    }

    @Test fun `the licence of the Episode that plays is left alone`() = runBlocking<Unit> {
        downloads.add("foyer", listOf(episode("a"), episode("b")))
        store.edit { all -> all.map { it.copy(completedAt = 1, source = DownloadSource("https://x/y", hls = false, tracks = emptyList(), licence = "old", licenceEndsAt = 50)) } }
        asked.clear()
        downloads.renewLicences(playing = "ftv::a")
        assertThat(asked).containsExactly("renew ftv::b")
    }
}
