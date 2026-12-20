package com.replaybox.app.update

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.update.OldAppUpdate.Step
import com.replaybox.core.handoff.HandoffNotice
import org.junit.Test
import java.io.File

class OldAppUpdateTest {

    private val apk = File("replaybox-1.1.1.apk")
    private val ready = UpdateState.Ready(AppVersion(1, 1, 1), apk)
    private val now = 100_000_000L
    private val present: (File) -> Boolean = { true }
    private val gone: (File) -> Boolean = { false }

    private fun step(
        notice: HandoffNotice?,
        lastCheck: CheckOutcome?,
        state: UpdateState,
        lastCheckAt: Long? = now - 1_000,
        exists: (File) -> Boolean = present,
    ) = OldAppUpdate.step(notice, lastCheck, lastCheckAt, now, state, exists)

    @Test
    fun `fetches only while the handoff waits for com_replaybox to update`() {
        assertThat(step(HandoffNotice.UPDATE_OLD, null, UpdateState.Idle, lastCheckAt = null)).isEqualTo(Step.FETCH)
        // Done, or com.replaybox gone or updated (no notice): the download goes.
        assertThat(step(HandoffNotice.DONE, CheckOutcome.READY, ready)).isEqualTo(Step.DISCARD)
        assertThat(step(null, CheckOutcome.READY, ready)).isEqualTo(Step.DISCARD)
        assertThat(step(null, null, UpdateState.Idle, lastCheckAt = null)).isEqualTo(Step.DISCARD)
    }

    @Test
    fun `one check per process unless the apk went away`() {
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.READY, ready)).isEqualTo(Step.KEEP)
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.UP_TO_DATE, UpdateState.Idle)).isEqualTo(Step.KEEP)
        // The system cleared the cache: download again rather than hand the installer nothing.
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.READY, ready, exists = gone)).isEqualTo(Step.FETCH)
    }

    @Test
    fun `after a failure, no new request before the retry delay`() {
        val justFailed = now - 1_000
        val longAgo = now - OldAppUpdate.RETRY_AFTER_MS
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.FAILED, UpdateState.Idle, lastCheckAt = justFailed)).isEqualTo(Step.KEEP)
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.FAILED, UpdateState.Idle, lastCheckAt = longAgo)).isEqualTo(Step.FETCH)
        assertThat(step(HandoffNotice.UPDATE_OLD, CheckOutcome.FAILED, UpdateState.Idle, lastCheckAt = null)).isEqualTo(Step.FETCH)
        // The retry delay never holds back the discard.
        assertThat(step(null, CheckOutcome.FAILED, UpdateState.Idle, lastCheckAt = justFailed)).isEqualTo(Step.DISCARD)
    }

    @Test
    fun `the chip shows a complete apk only while the handoff waits for the update`() {
        assertThat(OldAppUpdate.chip(HandoffNotice.UPDATE_OLD, ready)).isEqualTo(ready)
        assertThat(OldAppUpdate.chip(HandoffNotice.UPDATE_OLD, UpdateState.Idle)).isNull()
        assertThat(OldAppUpdate.chip(HandoffNotice.DONE, ready)).isNull()
        assertThat(OldAppUpdate.chip(null, ready)).isNull()
    }

    @Test
    fun `current version - only a com_replaybox older than 1_1_1 is updated`() {
        assertThat(OldAppUpdate.current("1.0.1")).isEqualTo(AppVersion(1, 0, 1))
        assertThat(OldAppUpdate.current("1.1.0")).isEqualTo(AppVersion(1, 1, 0))
        // Already 1.1.1 or newer: never touched (it exports; the import runs again).
        assertThat(OldAppUpdate.current("1.1.1")).isNull()
        assertThat(OldAppUpdate.current("1.2.0")).isNull()
        // Not installed, or a version name the updater cannot compare: nothing fetched.
        assertThat(OldAppUpdate.current(null)).isNull()
        assertThat(OldAppUpdate.current("1.0.1-dev")).isNull()
    }

    @Test
    fun `asks for the release that brought the export`() {
        assertThat(OldAppUpdate.TAG).isEqualTo("v1.1.1")
        assertThat(OldAppUpdate.EXPORT_VERSION).isEqualTo(AppVersion(1, 1, 1))
        assertThat(GitHubUpdateSource.releaseByTag(OldAppUpdate.TAG))
            .isEqualTo("https://api.github.com/repos/ouro84/replaybox/releases/tags/v1.1.1")
    }
}
