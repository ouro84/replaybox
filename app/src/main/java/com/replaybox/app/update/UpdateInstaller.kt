package com.replaybox.app.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a downloaded APK to the system package installer (user confirms there).
 * First time only: if Replaybox may not install unknown apps yet, opens the
 * system screen that grants it; the user then presses the banner again.
 */
object UpdateInstaller {

    /** The FileProvider of the manifest, `${applicationId}.updates`: follows the build's package. */
    fun authority(context: Context): String = "${context.packageName}.updates"

    private const val TAG = "UpdateInstaller"

    fun install(context: Context, apk: File) {
        // Started from the Activity (no NEW_TASK) so BACK from the system
        // screens returns to Replaybox, not to the launcher.
        val taskFlags = if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
        if (askedForGrant(context, taskFlags)) return
        context.startActivity(viewIntent(FileProvider.getUriForFile(context, authority(context), apk), taskFlags))
    }

    /**
     * com.replaybox's update from the new package's old-app chip (SPEC « Transfert local »): the
     * installer hands back a result to [launch] (an activity-result launcher of MainActivity)
     * instead of ending on its « Ouvrir / Terminé » screen. Its « Ouvrir » would land on
     * com.replaybox's « Replaybox a déménagé » and its uninstall button, and Android 14 defers the
     * package broadcast to a cached new package: back on the new package, the import runs at once.
     * Without an installer for [Intent.ACTION_INSTALL_PACKAGE], the plain [install] path. The
     * unknown-sources grant comes first, as for [install].
     */
    fun installReturning(activity: Activity, apk: File, launch: (Intent) -> Unit) {
        if (askedForGrant(activity, taskFlags = 0)) return
        val uri = FileProvider.getUriForFile(activity, authority(activity), apk)
        try {
            launch(returningIntent(uri))
        } catch (error: ActivityNotFoundException) {
            Log.w(TAG, "no installer for ACTION_INSTALL_PACKAGE, using ACTION_VIEW")
            activity.startActivity(viewIntent(uri, taskFlags = 0))
        }
    }

    /** The installer that answers with a result ([Intent.EXTRA_RETURN_RESULT]) and reads [uri]. */
    @Suppress("DEPRECATION") // ACTION_INSTALL_PACKAGE: deprecated for PackageInstaller sessions, still served on API 34+.
    fun returningIntent(uri: Uri): Intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setDataAndType(uri, APK_TYPE)
        .putExtra(Intent.EXTRA_RETURN_RESULT, true)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun viewIntent(uri: Uri, taskFlags: Int): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, APK_TYPE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or taskFlags)

    /** Opens the unknown-sources screen when Replaybox may not install apps yet; true when it did. */
    private fun askedForGrant(context: Context, taskFlags: Int): Boolean {
        if (context.packageManager.canRequestPackageInstalls()) return false
        val grant = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(taskFlags)
        return try {
            context.startActivity(grant)
            true
        } catch (error: ActivityNotFoundException) {
            // Some TV builds lack this screen: let the installer ask instead.
            Log.w(TAG, "no unknown-sources settings screen, trying the installer directly")
            false
        }
    }

    private const val APK_TYPE = "application/vnd.android.package-archive"
}
