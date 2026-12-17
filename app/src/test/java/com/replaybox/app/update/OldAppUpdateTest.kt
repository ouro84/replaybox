package com.replaybox.app.update

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.update.OldAppUpdate.Step
import com.replaybox.core.handoff.HandoffNotice
import org.junit.Test
import java.io.File

class OldAppUpdateTest {

    private val apk = File("replaybox-1.1.1.apk")
    private val ready = UpdateState.Ready(AppVersion(1, 1, 1), apk)

    @Test
    fun `fetches only while the handoff waits for com_replaybox to update`() {
        assertThat(OldAppUpdate.step(HandoffNotice.UPDATE_OLD, null, UpdateState.Idle)).isEqualTo(Step.FETCH)
        // Done, or com.replaybox gone or updated (no notice): the download goes.
        assertThat(OldAppUpdate.step(HandoffNotice.DONE, CheckOutcome.READY, ready)).isEqualTo(Step.DISCARD)
        assertThat(OldAppUpdate.step(null, CheckOutcome.READY, ready)).isEqualTo(Step.DISCARD)
        assertThat(OldAppUpdate.step(null, null, UpdateState.Idle)).isEqualTo(Step.DISCARD)
    }

    @Test
    fun `one check per process unless it failed or the apk went away`() {
        val present: (File) -> Boolean = { true }
        val gone: (File) -> Boolean = { false }
        assertThat(OldAppUpdate.step(HandoffNotice.UPDATE_OLD, CheckOutcome.READY, ready, present)).isEqualTo(Step.KEEP)
        assertThat(OldAppUpdate.step(HandoffNotice.UPDATE_OLD, CheckOutcome.UP_TO_DATE, UpdateState.Idle)).isEqualTo(Step.KEEP)
        assertThat(OldAppUpdate.step(HandoffNotice.UPDATE_OLD, CheckOutcome.FAILED, UpdateState.Idle)).isEqualTo(Step.FETCH)
        // The system cleared the cache: download again rather than hand the installer nothing.
        assertThat(OldAppUpdate.step(HandoffNotice.UPDATE_OLD, CheckOutcome.READY, ready, gone)).isEqualTo(Step.FETCH)
    }

    @Test
    fun `the chip shows a complete apk only while the handoff waits for the update`() {
        assertThat(OldAppUpdate.chip(HandoffNotice.UPDATE_OLD, ready)).isEqualTo(ready)
        assertThat(OldAppUpdate.chip(HandoffNotice.UPDATE_OLD, UpdateState.Idle)).isNull()
        assertThat(OldAppUpdate.chip(HandoffNotice.DONE, ready)).isNull()
        assertThat(OldAppUpdate.chip(null, ready)).isNull()
    }

    @Test
    fun `the chip takes the update notice's place, the done notice stays`() {
        assertThat(OldAppUpdate.notice(HandoffNotice.UPDATE_OLD, chip = ready)).isNull()
        assertThat(OldAppUpdate.notice(HandoffNotice.UPDATE_OLD, chip = null)).isEqualTo(HandoffNotice.UPDATE_OLD)
        assertThat(OldAppUpdate.notice(HandoffNotice.DONE, chip = null)).isEqualTo(HandoffNotice.DONE)
        assertThat(OldAppUpdate.notice(null, chip = null)).isNull()
    }

    @Test
    fun `current version - only a com_replaybox older than 1_1_1 is updated`() {
        assertThat(OldAppUpdate.current("1.0.1")).isEqualTo(AppVersion(1, 0, 1))
        assertThat(OldAppUpdate.current("1.1.0")).isEqualTo(AppVersion(1, 1, 0))
        // Already 1.1.1 or newer: never touched (it exports; the import reads it at the next start).
        assertThat(OldAppUpdate.current("1.1.1")).isNull()
        assertThat(OldAppUpdate.current("1.2.0")).isNull()
        // Not installed, or a version name the updater cannot compare: nothing fetched.
        assertThat(OldAppUpdate.current(null)).isNull()
        assertThat(OldAppUpdate.current("1.0.1-dev")).isNull()
    }

    @Test
    fun `asks for the release that brought the export`() {
        assertThat(OldAppUpdate.TAG).isEqualTo("v1.1.1")
        assertThat(GitHubUpdateSource.releaseByTag(OldAppUpdate.TAG))
            .isEqualTo("https://api.github.com/repos/ouro84/replaybox/releases/tags/v1.1.1")
    }
}
