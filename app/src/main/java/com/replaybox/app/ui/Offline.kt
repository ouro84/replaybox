package com.replaybox.app.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.replaybox.R
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.LicenceRules
import com.replaybox.core.model.EpisodeId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * True while the phone or tablet has no network. Never on the box, which has no Téléchargement to offer.
 * A gap of a moment, as between Wi-Fi and mobile data, is not told: nothing flashes, no Épisode suivant is lost.
 */
@Composable
internal fun rememberOffline(): Boolean {
    if (!LocalMobile.current) return false
    val context = LocalContext.current.applicationContext
    var offline by remember { mutableStateOf(Offline.now(context)) }
    // Not an effect keyed on the network: it would wait for the screen to be drawn, and the screen may be off.
    val scope = rememberCoroutineScope()
    DisposableEffect(context) {
        var gap: Job? = null
        val network = DefaultNetwork(context, withheld = true) { network ->
            gap?.cancel()
            if (network != null) offline = false
            else if (!offline) gap = scope.launch {
                delay(GAP_MS)
                offline = true
            }
        }
        network.start()
        onDispose {
            network.stop()
            gap?.cancel()
        }
    }
    return offline
}

private const val GAP_MS = 2_000L

/** What Replaybox says and plays without a network (pure but for [now], tested in OfflineTest). */
internal object Offline {
    fun now(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java).activeNetwork == null

    /** Why [item], the Téléchargement of the Épisode asked if any, does not play. */
    @StringRes
    fun reason(item: DownloadItem?, now: Long): Int = when {
        item?.status != DownloadStatus.Ready -> R.string.player_offline_not_downloaded
        LicenceRules.ended(item.record, now) -> R.string.player_offline_licence
        else -> R.string.player_error_playback
    }

    /** Whether the player can go on to [id] without a network: its file is here, whoever asked for it. */
    fun plays(id: EpisodeId, items: List<DownloadItem>?, now: Long): Boolean =
        items.orEmpty().any { it.record.episodeId == id.value && it.status == DownloadStatus.Ready && !LicenceRules.ended(it.record, now) }

    /** Whether the player goes on to [id] by itself: [reachable] (a network, and the account it needs), else from its file alone. */
    fun goesOn(id: EpisodeId, items: List<DownloadItem>?, now: Long, reachable: Boolean): Boolean =
        reachable || plays(id, items, now)

    /** The Épisodes of [records] whose file plays at [now]. */
    fun kept(records: List<DownloadRecord>, now: Long): Set<String> =
        records.filter { it.completedAt != null && !LicenceRules.ended(it, now) }.mapTo(HashSet()) { it.episodeId }
}
