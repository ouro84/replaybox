package com.replaybox.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.download.AddResult
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.download.DownloadOffer
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSpace

// What the screens share of the Téléchargements (DESIGN.md « Téléchargements »). Phone and tablet only.

/** Every Téléchargement of the device. Null on the box, and until they are read. */
@Composable
internal fun rememberDownloadItems(): List<DownloadItem>? {
    if (!LocalMobile.current) return null
    val flow = remember { ReplayboxApplication.downloadItems }
    val items by flow.collectAsState(initial = null)
    return items
}

/** No Téléchargement of this Épisode is offered: its Provider has none, or refused it. */
internal fun noDownload(episodeId: String): Boolean =
    !DownloadOffer.allows(episodeId) || ReplayboxApplication.downloadStore.isRefused(episodeId)

/** Asks for Téléchargements for the current Profile: the room first, then once in the app's life the notification. */
internal class DownloadRequests(private val askPermission: () -> Unit) {
    var noRoom by mutableStateOf<AddResult.NoRoom?>(null)

    fun add(records: List<DownloadRecord>) {
        when (val result = ReplayboxApplication.downloads.add(ReplayboxApplication.profiles.currentProfile.value.id, records)) {
            is AddResult.Added -> askPermission()
            is AddResult.NoRoom -> noRoom = result
        }
    }
}

@Composable
internal fun rememberDownloadRequests(): DownloadRequests {
    val context = LocalContext.current
    // Whatever the answer: a Téléchargement works without its notification.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember { DownloadRequests { if (firstAsk(context)) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) } }
}

/** True once: refused or not, the permission is not asked again. */
private fun firstAsk(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return false
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
    val prefs = context.getSharedPreferences("replaybox_downloads", Context.MODE_PRIVATE)
    if (prefs.getBoolean("notification_asked", false)) return false
    prefs.edit().putBoolean("notification_asked", true).apply()
    return true
}

/** « Pas assez de place »: nothing was added, and nothing is deleted for the viewer. */
@Composable
internal fun NoRoomDialog(noRoom: AddResult.NoRoom, onOpenDownloads: () -> Unit, onDismiss: () -> Unit) = ActionDialog(
    title = stringResource(R.string.download_no_room_title),
    hint = listOf(
        if (noRoom.promised > 0) {
            stringResource(R.string.download_no_room_queue, sizeText(noRoom.needed), sizeText(noRoom.promised))
        } else {
            stringResource(R.string.download_no_room_needed, sizeText(noRoom.needed))
        },
        stringResource(
            if (noRoom.free < DownloadSpace.KEPT_FREE) R.string.download_no_room_kept else R.string.download_no_room_free,
            sizeText(noRoom.free),
            stringResource(R.string.this_device),
        ),
    ).joinToString(" "),
    actions = listOf(DialogAction(stringResource(R.string.downloads_see), onOpenDownloads)),
    onDismiss = onDismiss,
    hintLines = 5,
)

@Composable
internal fun SeasonDownloadDialog(name: String, season: SeasonDownload, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val count = season.episodes.size
    ActionDialog(
        title = stringResource(R.string.download_season_title, name),
        hint = if (season.bytes > 0) {
            pluralStringResource(R.plurals.download_season_hint, count, count, sizeText(season.bytes))
        } else {
            pluralStringResource(R.plurals.download_season_hint_unsized, count, count)
        },
        actions = listOf(DialogAction(stringResource(R.string.download_confirm), onConfirm)),
        onDismiss = onDismiss,
    )
}

/** « 640 Mo », « 3,3 Go ». */
@Composable
internal fun sizeText(bytes: Long): String =
    ByteSize.of(bytes).let { stringResource(if (it.giga) R.string.size_giga else R.string.size_mega, it.number) }

/** « 45 % », « En attente », « Échec » or « Téléchargé », on an Épisode's own row. [remaining] follows it. */
@Composable
internal fun DownloadMark(status: DownloadStatus, remaining: String?, modifier: Modifier = Modifier) {
    val failed = status is DownloadStatus.Failed
    val text = when (status) {
        is DownloadStatus.Running -> stringResource(R.string.download_percent, status.percent)
        DownloadStatus.Waiting -> stringResource(R.string.download_queued)
        DownloadStatus.Ready -> stringResource(R.string.download_done)
        is DownloadStatus.Failed -> stringResource(R.string.download_failed)
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(DownloadIcon, contentDescription = null, tint = if (failed) Rb.error else Rb.textSecondary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            listOfNotNull(text, remaining).joinToString(" · "),
            style = RbType.meta,
            color = if (failed) Rb.error else Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Material « Download » (filled), drawn from its path like the rail's other icons. */
internal val DownloadIcon: ImageVector = materialIcon(name = "Filled.Download") {
    materialPath {
        moveTo(19f, 9f)
        horizontalLineToRelative(-4f)
        verticalLineTo(3f)
        horizontalLineTo(9f)
        verticalLineToRelative(6f)
        horizontalLineTo(5f)
        lineToRelative(7f, 7f)
        lineToRelative(7f, -7f)
        close()
        moveTo(5f, 18f)
        verticalLineToRelative(2f)
        horizontalLineToRelative(14f)
        verticalLineToRelative(-2f)
        horizontalLineTo(5f)
        close()
    }
}
