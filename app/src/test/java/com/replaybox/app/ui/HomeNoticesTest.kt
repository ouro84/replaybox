package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.update.AppVersion
import com.replaybox.app.update.UpdateState
import com.replaybox.core.handoff.HandoffNotice
import com.replaybox.core.sync.SyncProblem
import org.junit.Test
import java.io.File

class HomeNoticesTest {

    private val stale = StaleNotice(asOf = 1L, sources = "TF1", sourceCount = 1)
    private val oldReady = UpdateState.Ready(AppVersion(1, 1, 1), File("old/replaybox-1.1.1.apk"))
    private val appReady = UpdateState.Ready(AppVersion(1, 1, 3), File("replaybox-1.1.3.apk"))

    private fun notices(
        stale: StaleNotice? = null,
        handoff: HandoffNotice? = null,
        transferring: Boolean = false,
        syncReconnect: Boolean = false,
        sync: SyncProblem? = null,
        oldUpdate: UpdateState = UpdateState.Idle,
        update: UpdateState = UpdateState.Idle,
        offline: Boolean = false,
    ) = homeNotices(stale, handoff, transferring, syncReconnect, sync, oldUpdate, update, offline)

    @Test
    fun `nothing to say - empty`() {
        val none = notices()
        assertThat(none.any).isFalse()
        assertThat(none.chips).isEqualTo(0)
    }

    @Test
    fun `order - informing pills first, then the chips nearest the content`() {
        val lines = notices(
            stale = stale,
            handoff = HandoffNotice.DONE,
            syncReconnect = true,
            sync = SyncProblem.DRIVE_FULL,
            update = appReady,
        ).lines
        assertThat(lines).containsExactly(
            HomeLine.Stale(stale),
            HomeLine.Handoff(HandoffLine.DONE),
            HomeLine.SyncReconnect,
            HomeLine.Sync(SyncProblem.DRIVE_FULL),
            HomeLine.AppUpdateChip(appReady),
        ).inOrder()
    }

    @Test
    fun `without a network, its chip comes before the updates`() {
        val notices = notices(stale = stale, update = appReady, offline = true)
        assertThat(notices.lines).containsExactly(HomeLine.Stale(stale), HomeLine.OfflineChip, HomeLine.AppUpdateChip(appReady)).inOrder()
        assertThat(notices.chips).isEqualTo(2)
    }

    @Test
    fun `waiting for com_replaybox's update - the notice alone until the apk is ready`() {
        assertThat(notices(handoff = HandoffNotice.UPDATE_OLD).lines)
            .containsExactly(HomeLine.Handoff(HandoffLine.UPDATE_OLD))
    }

    @Test
    fun `the old-app chip comes with a lead-in line that keeps the why, above this app's chip`() {
        val both = notices(handoff = HandoffNotice.UPDATE_OLD, oldUpdate = oldReady, update = appReady)
        assertThat(both.lines).containsExactly(
            HomeLine.Handoff(HandoffLine.UPDATE_OLD_LEAD),
            HomeLine.OldAppChip(oldReady),
            HomeLine.AppUpdateChip(appReady),
        ).inOrder()
        assertThat(both.chips).isEqualTo(2)
    }

    @Test
    fun `the old-app chip only while the handoff waits for the update`() {
        assertThat(notices(handoff = null, oldUpdate = oldReady).any).isFalse()
        assertThat(notices(handoff = HandoffNotice.DONE, oldUpdate = oldReady).lines)
            .containsExactly(HomeLine.Handoff(HandoffLine.DONE))
    }

    @Test
    fun `while the import runs again, the line says so and no old-app chip shows`() {
        val lines = notices(handoff = HandoffNotice.UPDATE_OLD, transferring = true, oldUpdate = oldReady).lines
        assertThat(lines).containsExactly(HomeLine.Handoff(HandoffLine.TRANSFERRING))
        // Also once com.replaybox exports and the notice is gone (re-read before the restart).
        assertThat(notices(handoff = null, transferring = true).lines).containsExactly(HomeLine.Handoff(HandoffLine.TRANSFERRING))
    }

    @Test
    fun `counts the reconnect notice and the chips, never a sync problem without Home words`() {
        assertThat(notices(syncReconnect = true).any).isTrue()
        assertThat(notices(handoff = HandoffNotice.UPDATE_OLD, oldUpdate = oldReady).any).isTrue()
        assertThat(notices(sync = SyncProblem.OFFLINE).any).isFalse()
        assertThat(notices(sync = SyncProblem.RETRY_LATER).any).isFalse()
    }
}
