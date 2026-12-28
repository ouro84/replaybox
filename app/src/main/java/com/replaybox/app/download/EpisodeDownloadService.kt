package com.replaybox.app.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.ui.MainActivity

/**
 * Keeps the process alive while the queue runs. Its notification says how far the Épisode is, and leaves
 * with the queue: no « Téléchargé », no failure (DESIGN.md « Download notification »).
 */
@OptIn(UnstableApi::class)
class EpisodeDownloadService : DownloadService(
    NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL,
    R.string.download_channel,
    /* channelDescriptionResourceId = */ 0,
) {
    override fun getDownloadManager(): DownloadManager = ReplayboxApplication.downloadQueue.manager

    /** Android 12+ would refuse a start from the background: the app goes on when it opens again. */
    override fun getScheduler(): Scheduler? = null

    /**
     * « Téléchargements », whatever screen is open. The launcher's own intent with an extra: with another
     * action, the next tap on Replaybox's icon would put a second MainActivity over this one.
     */
    private fun openDownloads(): PendingIntent = PendingIntent.getActivity(
        this,
        OPEN_DOWNLOADS,
        Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .putExtra(MainActivity.EXTRA_DOWNLOADS, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openDownloads())
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
        val current = downloads.firstOrNull { it.state == Download.STATE_DOWNLOADING } ?: downloads.firstOrNull { !it.isTerminalState }
        val record = current?.let { ReplayboxApplication.downloadStore.get(it.request.id) }
            // Between two Épisodes, or while one is taken off the disk.
            ?: return builder.setContentTitle(getString(R.string.download_channel)).setProgress(0, 0, true).build()
        val percent = current.percentDownloaded.coerceIn(0f, 100f).toInt()
        val waiting = notMetRequirements != 0
        val text = if (waiting) getString(R.string.download_waiting, record.episodeTitle) else getString(R.string.download_progress, record.episodeTitle, percent)
        val cancel = buildRemoveDownloadIntent(this, EpisodeDownloadService::class.java, record.episodeId, /* foreground = */ false)
        return builder
            .setContentTitle(record.showTitle)
            .setContentText(text)
            .setProgress(100, percent, /* indeterminate = */ !waiting && percent == 0)
            .addAction(0, getString(R.string.download_cancel), PendingIntent.getService(this, 0, cancel, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    private companion object {
        /** Far from the media notification's, which counts up from 1001. */
        const val NOTIFICATION_ID = 62

        /** Not 0, the player's notification: extras do not tell two PendingIntents apart. */
        const val OPEN_DOWNLOADS = 1
        const val CHANNEL = "downloads"
    }
}
