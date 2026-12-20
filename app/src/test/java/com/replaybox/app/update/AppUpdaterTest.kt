package com.replaybox.app.update

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AppUpdaterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeSource(
        var release: JsonObject?,
        val payload: ByteArray = ByteArray(APK_SIZE) { 7 },
        val failLatest: Boolean = false,
        val failDownload: Boolean = false,
        /** Holds latestRelease() until completed: a check that is still running. */
        val latestGate: CompletableDeferred<Unit>? = null,
    ) : UpdateSource {
        var latestCalls = 0
        val downloads = mutableListOf<String>()

        override suspend fun latestRelease(): JsonObject? {
            latestCalls++
            latestGate?.await()
            if (failLatest) throw IOException("offline")
            return release
        }

        override suspend fun download(url: String, target: File) {
            downloads += url
            if (failDownload) throw IOException("connection reset")
            target.writeBytes(payload)
        }
    }

    private fun release(tag: String, size: Int = APK_SIZE): JsonObject = Json.parseToJsonElement(
        """{"tag_name":"$tag","draft":false,"prerelease":false,"assets":[
           {"name":"replaybox-${tag.removePrefix("v")}-debug.apk","state":"uploaded","size":99,
            "browser_download_url":"https://example.invalid/debug.apk"},
           {"name":"replaybox-${tag.removePrefix("v")}-release.apk","state":"uploaded","size":$size,
            "browser_download_url":"https://example.invalid/$tag/release.apk"}]}""",
    ).jsonObject

    private fun updater(source: UpdateSource, current: String = "0.3.0"): AppUpdater =
        AppUpdater(AppVersion.parse(current)!!, source, temp.root)

    @Test
    fun `up to date - one request, no download, stays idle`() {
        runBlocking {
            val source = FakeSource(release("v0.3.0"))
            val updater = updater(source)
            updater.check()
            assertThat(source.latestCalls).isEqualTo(1)
            assertThat(source.downloads).isEmpty()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
        }
    }

    @Test
    fun `older release on github - no download`() {
        runBlocking {
            val source = FakeSource(release("v0.2.0"))
            val updater = updater(source)
            updater.check()
            assertThat(source.downloads).isEmpty()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
        }
    }

    @Test
    fun `newer release - downloads the release apk and becomes ready`() {
        runBlocking {
            val source = FakeSource(release("v0.3.1"))
            val updater = updater(source)
            updater.check()
            assertThat(source.downloads).containsExactly("https://example.invalid/v0.3.1/release.apk")
            val ready = updater.state.value as UpdateState.Ready
            assertThat(ready.version).isEqualTo(AppVersion(0, 3, 1))
            assertThat(ready.apk.length()).isEqualTo(APK_SIZE.toLong())
            assertThat(ready.apk.parentFile).isEqualTo(temp.root)
            assertThat(temp.root.list()!!.toList()).containsExactly(ready.apk.name)
        }
    }

    @Test
    fun `apk already downloaded for that version - no second download`() {
        runBlocking {
            val source = FakeSource(release("v0.3.1"))
            updater(source).check()
            val again = updater(source)
            again.check()
            assertThat(source.downloads).hasSize(1)
            assertThat(again.state.value).isInstanceOf(UpdateState.Ready::class.java)
        }
    }

    @Test
    fun `truncated download is discarded and stays idle`() {
        runBlocking {
            val source = FakeSource(release("v0.3.1", size = APK_SIZE + 10))
            val updater = updater(source)
            updater.check()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `network failures are silent`() {
        runBlocking {
            val offline = updater(FakeSource(release("v0.3.1"), failLatest = true))
            offline.check()
            assertThat(offline.state.value).isEqualTo(UpdateState.Idle)

            val broken = updater(FakeSource(release("v0.3.1"), failDownload = true))
            broken.check()
            assertThat(broken.state.value).isEqualTo(UpdateState.Idle)
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `no published release - idle`() {
        runBlocking {
            val updater = updater(FakeSource(null))
            updater.check()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
        }
    }

    @Test
    fun `once up to date, stale downloaded apks are deleted`() {
        runBlocking {
            File(temp.root, "replaybox-0.3.0.apk").writeBytes(ByteArray(3))
            File(temp.root, "replaybox-0.3.1.apk.part").writeBytes(ByteArray(3))
            val updater = updater(FakeSource(release("v0.3.0")))
            updater.check()
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    private companion object {
        const val APK_SIZE = 64
    }

    @Test
    fun `last check outcome tells up to date, ready and failed apart`() {
        runBlocking {
            val upToDate = updater(FakeSource(release("v0.3.0")))
            assertThat(upToDate.lastCheck.value).isNull()
            upToDate.check()
            assertThat(upToDate.lastCheck.value).isEqualTo(CheckOutcome.UP_TO_DATE)
            assertThat(upToDate.checking.value).isFalse()

            val none = updater(FakeSource(null))
            none.check()
            assertThat(none.lastCheck.value).isEqualTo(CheckOutcome.UP_TO_DATE)

            val ready = updater(FakeSource(release("v0.3.1")))
            ready.check()
            assertThat(ready.lastCheck.value).isEqualTo(CheckOutcome.READY)
        }
    }

    @Test
    fun `offline, broken or truncated downloads report a failed check`() {
        runBlocking {
            val offline = updater(FakeSource(release("v0.3.1"), failLatest = true))
            offline.check()
            assertThat(offline.lastCheck.value).isEqualTo(CheckOutcome.FAILED)

            val broken = updater(FakeSource(release("v0.3.1"), failDownload = true))
            broken.check()
            assertThat(broken.lastCheck.value).isEqualTo(CheckOutcome.FAILED)

            val truncated = updater(FakeSource(release("v0.3.1", size = APK_SIZE + 10)))
            truncated.check()
            assertThat(truncated.lastCheck.value).isEqualTo(CheckOutcome.FAILED)
            assertThat(truncated.state.value).isEqualTo(UpdateState.Idle)
        }
    }

    @Test
    fun `purges only its own files - another updater's sub-directory stays`() {
        runBlocking {
            val old = File(temp.root, "old").apply { mkdirs() }
            File(old, "replaybox-1.1.1.apk").writeBytes(ByteArray(3))
            updater(FakeSource(release("v0.3.0"))).check()
            assertThat(File(old, "replaybox-1.1.1.apk").exists()).isTrue()
        }
    }

    @Test
    fun `discard deletes the downloaded apk and goes back to idle`() {
        runBlocking {
            val updater = updater(FakeSource(release("v0.3.1")))
            updater.check()
            assertThat(updater.state.value).isInstanceOf(UpdateState.Ready::class.java)
            updater.discard()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(updater.lastCheck.value).isNull()
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `no current version - no request, downloads purged, idle`() {
        runBlocking {
            File(temp.root, "replaybox-1.1.1.apk").writeBytes(ByteArray(3))
            val source = FakeSource(release("v1.1.1"))
            val updater = AppUpdater({ null }, source, temp.root)
            updater.check()
            assertThat(source.latestCalls).isEqualTo(0)
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(updater.lastCheck.value).isEqualTo(CheckOutcome.UP_TO_DATE)
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `com_replaybox's updater - reads the version at each check, by tag`() {
        runBlocking {
            // The new package's second instance (SPEC « Transfert local »): its source answers the
            // v1.1.1 tag, its current version is com.replaybox's installed one.
            var oldVersion: String? = "1.0.1"
            val source = FakeSource(release("v1.1.1"))
            val dir = File(temp.root, "old")
            val updater = AppUpdater({ OldAppUpdate.current(oldVersion) }, source, dir)
            updater.check()
            val ready = updater.state.value as UpdateState.Ready
            assertThat(ready.version).isEqualTo(AppVersion(1, 1, 1))
            assertThat(ready.apk.parentFile).isEqualTo(dir)
            assertThat(source.downloads).containsExactly("https://example.invalid/v1.1.1/release.apk")

            oldVersion = "1.1.1"
            updater.check()
            assertThat(source.latestCalls).isEqualTo(1)
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(dir.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `an apk the updater may not offer is deleted and the check fails`() {
        runBlocking {
            val source = FakeSource(release("v0.3.1"))
            val updater = AppUpdater(AppVersion(0, 3, 0), source, temp.root, accept = { false })
            updater.check()
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(updater.lastCheck.value).isEqualTo(CheckOutcome.FAILED)
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `a refused release is never downloaded again, at the next starts either`() {
        runBlocking {
            val store = RefusedApkStore.InMemory()
            val source = FakeSource(release("v0.3.1"))
            AppUpdater(AppVersion(0, 3, 0), source, temp.root, accept = { false }, refused = store).check()
            assertThat(source.downloads).hasSize(1)
            // A new process, same store (prefs in the app): no download, nothing to offer.
            val next = AppUpdater(AppVersion(0, 3, 0), source, temp.root, accept = { false }, refused = store)
            next.check()
            assertThat(source.downloads).hasSize(1)
            assertThat(next.state.value).isEqualTo(UpdateState.Idle)
            assertThat(next.lastCheck.value).isEqualTo(CheckOutcome.UP_TO_DATE)
            // Another release (or the same version re-uploaded with another size) is tried.
            source.release = release("v0.3.2")
            next.check()
            assertThat(source.downloads).hasSize(2)
            source.release = release("v0.3.2", size = APK_SIZE + 1)
            AppUpdater(AppVersion(0, 3, 0), FakeSource(source.release, payload = ByteArray(APK_SIZE + 1)), temp.root, refused = store)
                .also { it.check() }
                .let { assertThat(it.state.value).isInstanceOf(UpdateState.Ready::class.java) }
        }
    }

    @Test
    fun `an unreadable apk fails the check but is not refused - the next check downloads again`() {
        runBlocking {
            val store = RefusedApkStore.InMemory()
            val source = FakeSource(release("v0.3.1"))
            val updater = AppUpdater(AppVersion(0, 3, 0), source, temp.root, accept = { null }, refused = store)
            updater.check()
            assertThat(updater.lastCheck.value).isEqualTo(CheckOutcome.FAILED)
            assertThat(temp.root.list()!!.toList()).isEmpty()
            assertThat(store.refused(AppVersion(0, 3, 1), APK_SIZE.toLong())).isFalse()
            updater.check()
            assertThat(source.downloads).hasSize(2)
        }
    }

    @Test
    fun `a complete apk reused from disk passes the same check`() {
        runBlocking {
            File(temp.root, "replaybox-0.3.1.apk").writeBytes(ByteArray(APK_SIZE))
            val source = FakeSource(release("v0.3.1"))
            val checked = mutableListOf<String>()
            val updater = AppUpdater(AppVersion(0, 3, 0), source, temp.root, accept = { checked += it.name; false })
            updater.check()
            assertThat(source.downloads).isEmpty()
            assertThat(checked).contains("replaybox-0.3.1.apk")
            assertThat(updater.state.value).isEqualTo(UpdateState.Idle)
            assertThat(temp.root.list()!!.toList()).isEmpty()
        }
    }

    @Test
    fun `offline - a complete accepted apk on disk newer than the running version is offered`() {
        runBlocking {
            // The unknown-sources grant killed the process; the new one cannot reach GitHub.
            File(temp.root, "replaybox-0.3.1.apk").writeBytes(ByteArray(APK_SIZE))
            File(temp.root, "replaybox-0.3.2.apk.part").writeBytes(ByteArray(3))
            val updater = updater(FakeSource(release("v0.3.1"), failLatest = true))
            updater.check()
            val ready = updater.state.value as UpdateState.Ready
            assertThat(ready.version).isEqualTo(AppVersion(0, 3, 1))
            assertThat(ready.apk.name).isEqualTo("replaybox-0.3.1.apk")
            assertThat(updater.lastCheck.value).isEqualTo(CheckOutcome.READY)
        }
    }

    @Test
    fun `offline - nothing older, nothing refused, no partial is offered`() {
        runBlocking {
            File(temp.root, "replaybox-0.2.9.apk").writeBytes(ByteArray(APK_SIZE))
            File(temp.root, "replaybox-0.3.1.apk.part").writeBytes(ByteArray(APK_SIZE))
            val older = updater(FakeSource(null, failLatest = true))
            older.check()
            assertThat(older.state.value).isEqualTo(UpdateState.Idle)
            assertThat(older.lastCheck.value).isEqualTo(CheckOutcome.FAILED)

            File(temp.root, "replaybox-0.3.1.apk").writeBytes(ByteArray(APK_SIZE))
            val refused = AppUpdater(AppVersion(0, 3, 0), FakeSource(null, failLatest = true), temp.root, accept = { false })
            refused.check()
            assertThat(refused.state.value).isEqualTo(UpdateState.Idle)
        }
    }

    @Test
    fun `discard while a check runs is a no-op`() {
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val updater = updater(FakeSource(release("v0.3.1"), latestGate = gate))
            val running = async { updater.check() }
            yield()
            assertThat(updater.checking.value).isTrue()
            updater.discard()
            gate.complete(Unit)
            running.await()
            assertThat(updater.state.value).isInstanceOf(UpdateState.Ready::class.java)
            assertThat(updater.lastCheck.value).isEqualTo(CheckOutcome.READY)
        }
    }

    @Test
    fun `the last check time comes from the clock`() {
        runBlocking {
            var now = 42L
            val updater = AppUpdater({ AppVersion(0, 3, 0) }, FakeSource(release("v0.3.0")), temp.root, clock = { now })
            assertThat(updater.lastCheckAt).isNull()
            updater.check()
            assertThat(updater.lastCheckAt).isEqualTo(42L)
            now = 99L
            updater.check()
            assertThat(updater.lastCheckAt).isEqualTo(99L)
        }
    }
}
