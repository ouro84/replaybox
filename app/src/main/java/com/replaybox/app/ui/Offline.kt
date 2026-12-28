package com.replaybox.app.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.replaybox.R
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.download.LicenceRules
import com.replaybox.core.model.EpisodeId

/** True while the phone or tablet has no network. Never on the box, which has no Téléchargement to offer. */
@Composable
internal fun rememberOffline(): Boolean {
    if (!LocalMobile.current) return false
    val context = LocalContext.current.applicationContext
    var offline by remember { mutableStateOf(Offline.now(context)) }
    DisposableEffect(context) {
        val network = DefaultNetwork(context, withheld = true) { offline = it == null }
        network.start()
        onDispose(network::stop)
    }
    return offline
}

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
}
