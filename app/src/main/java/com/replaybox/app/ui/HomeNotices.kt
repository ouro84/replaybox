package com.replaybox.app.ui

import androidx.compose.runtime.Immutable
import com.replaybox.app.update.OldAppUpdate
import com.replaybox.app.update.UpdateState
import com.replaybox.core.handoff.HandoffNotice
import com.replaybox.core.sync.SyncProblem

/** What the handoff line of Home says (DESIGN.md « Handoff notice »). */
internal enum class HandoffLine {
    /** Everything came over and com.replaybox is still installed. */
    DONE,

    /** The import waits for com.replaybox to be updated, and its APK is not ready (yet). */
    UPDATE_OLD,

    /** The same wait, with the old-app update chip right under it: the line keeps the « why ». */
    UPDATE_OLD_LEAD,

    /** The import runs again in this process (com.replaybox just gained its export). */
    TRANSFERRING,
}

/** One element of Home's status line, top to bottom (DESIGN.md « Status line and chips »). */
internal sealed interface HomeLine {
    data class Stale(val notice: StaleNotice) : HomeLine

    data class Handoff(val line: HandoffLine) : HomeLine

    object SyncReconnect : HomeLine

    data class Sync(val problem: SyncProblem) : HomeLine

    /** « Mettre à jour l'ancienne Replaybox » + « Installer »: focusable. */
    data class OldAppChip(val ready: UpdateState.Ready) : HomeLine

    /** « Mise à jour X.Y.Z prête » + « Installer »: focusable. */
    data class AppUpdateChip(val ready: UpdateState.Ready) : HomeLine

    /** « Pas de réseau » + « Voir les Téléchargements »: focusable, phone and tablet only. */
    object OfflineChip : HomeLine
}

/** Home's status line, in display order; empty when it shows nothing. */
@Immutable
internal data class HomeNotices(val lines: List<HomeLine>) {
    val any: Boolean get() = lines.isNotEmpty()

    /** How many focusable chips it holds. */
    val chips: Int get() = lines.count { it is HomeLine.OldAppChip || it is HomeLine.AppUpdateChip || it is HomeLine.OfflineChip }
}

/**
 * The status line from Home's inputs (pure, tested in HomeNoticesTest): the informing pills, then
 * the chips nearest the content. While the import runs again ([transferring]) the handoff line says
 * so and no old-app chip shows. The old-app chip shows only while the handoff waits for
 * com.replaybox's update ([OldAppUpdate.chip]), and the waiting line then becomes its lead-in.
 * A sync problem shows only when it has Home words ([SyncUi.homeText]).
 */
internal fun homeNotices(
    stale: StaleNotice?,
    handoff: HandoffNotice?,
    transferring: Boolean,
    syncReconnect: Boolean,
    sync: SyncProblem?,
    oldUpdate: UpdateState,
    update: UpdateState,
    offline: Boolean = false,
): HomeNotices {
    val oldChip = if (transferring) null else OldAppUpdate.chip(handoff, oldUpdate)
    val handoffLine = when {
        transferring -> HandoffLine.TRANSFERRING
        handoff == HandoffNotice.DONE -> HandoffLine.DONE
        handoff == HandoffNotice.UPDATE_OLD -> if (oldChip != null) HandoffLine.UPDATE_OLD_LEAD else HandoffLine.UPDATE_OLD
        else -> null
    }
    return HomeNotices(
        listOfNotNull(
            stale?.let(HomeLine::Stale),
            handoffLine?.let(HomeLine::Handoff),
            HomeLine.SyncReconnect.takeIf { syncReconnect },
            sync?.takeIf { SyncUi.homeText(it) != null }?.let(HomeLine::Sync),
            HomeLine.OfflineChip.takeIf { offline },
            oldChip?.let(HomeLine::OldAppChip),
            (update as? UpdateState.Ready)?.let(HomeLine::AppUpdateChip),
        ),
    )
}
