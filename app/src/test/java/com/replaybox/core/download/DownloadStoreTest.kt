package com.replaybox.core.download

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread

class DownloadStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "downloads.json") }

    private fun record(id: String) = DownloadRecord(id, "show", "Programme", "Épisode $id", owners = listOf("foyer"), addedAt = 1)

    @Test fun `read back by the next process`() {
        val full = record("ftv::a").copy(
            source = DownloadSource("https://h/m.mpd", hls = false, tracks = listOf("0.0.1"), licence = "AQI="),
            completedAt = 5, failure = DownloadFailure.SPACE,
        )
        DownloadStore(file).put(full)
        assertThat(DownloadStore(file).records.value).containsExactly(full)
    }

    @Test fun `put replaces, update changes, remove removes`() {
        val store = DownloadStore(file)
        store.put(record("a")); store.put(record("b")); store.put(record("a").copy(addedAt = 9))
        store.update("b") { it.copy(owners = it.owners + "x") }
        store.update("gone") { error("not called") }
        assertThat(store.records.value.map { it.episodeId }).containsExactly("a", "b").inOrder()
        assertThat(store.get("a")!!.addedAt).isEqualTo(9)
        assertThat(store.get("b")!!.owners).containsExactly("foyer", "x")
        store.remove("a")
        assertThat(DownloadStore(file).records.value.map { it.episodeId }).containsExactly("b")
    }

    @Test fun `a field of a later version is ignored`() {
        file.writeText("""{"records":[{"episodeId":"a","showId":"s","showTitle":"P","episodeTitle":"E","owners":["foyer"],"addedAt":1,"later":true}],"more":1}""")
        assertThat(DownloadStore(file).get("a")).isNotNull()
    }

    @Test fun `one unreadable record does not lose the others`() {
        file.writeText("""{"records":[{"episodeId":"broken"},{"episodeId":"a","showId":"s","showTitle":"P","episodeTitle":"E","owners":["foyer"],"addedAt":1}]}""")
        assertThat(DownloadStore(file).records.value.map { it.episodeId }).containsExactly("a")
    }

    @Test fun `an unreadable file is an empty list`() {
        file.writeText("{\"records\":[")
        val store = DownloadStore(file)
        assertThat(store.records.value).isEmpty()
        store.put(record("a"))
        assertThat(DownloadStore(file).get("a")).isNotNull()
    }

    @Test fun `a licence replaced or removed is told once`() {
        val gone = mutableListOf<String>()
        val store = DownloadStore(file, gone::add)
        fun with(licence: String) = record("a").copy(source = DownloadSource("https://h/m.mpd", false, listOf("0.0.1"), licence = licence))
        store.put(with("one"))
        store.update("a") { it.copy(completedAt = 5) }
        assertThat(gone).isEmpty()
        store.put(with("two"))
        assertThat(gone).containsExactly("one")
        store.remove("a")
        assertThat(gone).containsExactly("one", "two").inOrder()
    }

    @Test fun `updates from several threads are all kept`() {
        val store = DownloadStore(file)
        store.put(record("a")); store.put(record("b"))
        listOf("a", "b").map { id -> thread { repeat(50) { n -> store.update(id) { it.copy(owners = it.owners + "$n") } } } }.forEach { it.join() }
        val read = DownloadStore(file)
        assertThat(read.get("a")!!.owners).hasSize(51)
        assertThat(read.get("b")!!.owners).hasSize(51)
    }
}
