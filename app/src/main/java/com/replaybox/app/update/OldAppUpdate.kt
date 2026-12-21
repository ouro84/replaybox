package com.replaybox.app.update

import com.replaybox.core.handoff.HandoffNotice
import java.io.File

/**
 * In the new package, com.replaybox older than 1.1.1 has no export: the local handoff is owed but
 * reads nothing ([HandoffNotice.UPDATE_OLD]). Home then offers to update it in place with the
 * v1.1.1 release APK (com.replaybox, same signers), downloaded by a second [AppUpdater]. Once
 * com.replaybox is 1.1.1, the import runs again at once ([com.replaybox.core.handoff.HandoffRerun],
 * SPEC « Transfert local »). Pure rules, tested in OldAppUpdateTest.
 */
object OldAppUpdate {

    /** The release that brought the export: the last com.replaybox anyone needs. */
    const val TAG = "v1.1.1"

    /** com.replaybox's first version with the export. */
    val EXPORT_VERSION = AppVersion(1, 1, 1)

    /** After a failed check, no new request before this (monotonic ms), like Home's catalogue recheck. */
    const val RETRY_AFTER_MS: Long = 10 * 60 * 1000

    enum class Step {
        /** Check the v1.1.1 release and download its APK (reused when already complete). */
        FETCH,

        /** This process already checked: the chip shows what it found. */
        KEEP,

        /** Nothing to update any more (handoff done, com.replaybox gone or updated): delete the download. */
        DISCARD,
    }

    /**
     * What to do at each start of Home, once [notice] is read again. One check per process while
     * the handoff waits; after a failure, again once [RETRY_AFTER_MS] went by since [lastCheckAt]
     * (on the same monotonic clock as [now]); and when the system cleared the downloaded APK.
     * [exists] touches the disk: call this off the main thread.
     */
    fun step(
        notice: HandoffNotice?,
        lastCheck: CheckOutcome?,
        lastCheckAt: Long?,
        now: Long,
        state: UpdateState,
        exists: (File) -> Boolean = File::exists,
    ): Step = when {
        notice != HandoffNotice.UPDATE_OLD -> Step.DISCARD
        lastCheck == null -> Step.FETCH
        lastCheck == CheckOutcome.FAILED ->
            if (lastCheckAt == null || now - lastCheckAt >= RETRY_AFTER_MS) Step.FETCH else Step.KEEP
        state is UpdateState.Ready && !exists(state.apk) -> Step.FETCH
        else -> Step.KEEP
    }

    /** The chip's APK: a complete download, only while the handoff waits for com.replaybox's update. */
    fun chip(notice: HandoffNotice?, state: UpdateState): UpdateState.Ready? =
        (state as? UpdateState.Ready)?.takeIf { notice == HandoffNotice.UPDATE_OLD }

    /**
     * com.replaybox's installed version as the updater's current one; null (nothing fetched) when
     * it is not installed, not X.Y.Z, or already 1.1.1 or newer: such a com.replaybox is never touched.
     */
    fun current(versionName: String?): AppVersion? =
        versionName?.let(AppVersion::parse)?.takeIf { it < EXPORT_VERSION }
}
