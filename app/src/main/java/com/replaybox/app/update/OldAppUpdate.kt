package com.replaybox.app.update

import com.replaybox.core.handoff.HandoffNotice
import java.io.File

/**
 * In the new package, com.replaybox older than 1.1.1 has no export: the local handoff is owed but
 * reads nothing ([HandoffNotice.UPDATE_OLD]). Home then offers to update it in place with the
 * v1.1.1 release APK (com.replaybox, same signers), downloaded by a second [AppUpdater]. Once
 * com.replaybox is 1.1.1, the next start of the new package imports (SPEC « Transfert local »).
 * Pure rules, tested in OldAppUpdateTest.
 */
object OldAppUpdate {

    /** The release that brought the export: the last com.replaybox anyone needs. */
    const val TAG = "v1.1.1"

    private val EXPORT_VERSION = AppVersion(1, 1, 1)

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
     * the handoff waits, again after a failure, or when the system cleared the downloaded APK.
     */
    fun step(
        notice: HandoffNotice?,
        lastCheck: CheckOutcome?,
        state: UpdateState,
        exists: (File) -> Boolean = File::exists,
    ): Step = when {
        notice != HandoffNotice.UPDATE_OLD -> Step.DISCARD
        lastCheck == null || lastCheck == CheckOutcome.FAILED -> Step.FETCH
        state is UpdateState.Ready && !exists(state.apk) -> Step.FETCH
        else -> Step.KEEP
    }

    /** The chip's APK: a complete download, only while the handoff waits for com.replaybox's update. */
    fun chip(notice: HandoffNotice?, state: UpdateState): UpdateState.Ready? =
        (state as? UpdateState.Ready)?.takeIf { notice == HandoffNotice.UPDATE_OLD }

    /** The handoff notice beside the chip: the chip says « update » itself, so it takes that notice's place. */
    fun notice(notice: HandoffNotice?, chip: UpdateState.Ready?): HandoffNotice? =
        notice.takeUnless { it == HandoffNotice.UPDATE_OLD && chip != null }

    /**
     * com.replaybox's installed version as the updater's current one; null (nothing fetched) when
     * it is not installed, not X.Y.Z, or already 1.1.1 or newer: such a com.replaybox is never touched.
     */
    fun current(versionName: String?): AppVersion? =
        versionName?.let(AppVersion::parse)?.takeIf { it < EXPORT_VERSION }
}
