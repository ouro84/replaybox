package com.replaybox.app.update

import android.content.pm.PackageManager
import com.replaybox.core.handoff.HandoffPackages
import java.io.File

/** What a downloaded APK says of itself (`PackageManager.getPackageArchiveInfo`); null when unreadable. */
data class ApkInfo(val packageName: String, val versionName: String?)

/**
 * Which downloaded APK an updater may offer (SPEC « Auto-update »). Pure rules on [ApkInfo]; the
 * app reads it with [read]. The signer is not checked here: the system installer refuses an
 * update signed otherwise than the installed package.
 */
object ApkCheck {

    /**
     * This app's own updater: an APK of this very package. com.replaybox (an emergency build) also
     * takes the new package: that is how its users move ([HandoffPackages]). Anything else (say an
     * emergency com.replaybox release published as the latest) is never offered by the new package.
     */
    fun selfUpdate(info: ApkInfo?, selfPackage: String): Boolean = when (info?.packageName) {
        null -> false
        selfPackage -> true
        HandoffPackages.NEW -> selfPackage == HandoffPackages.OLD
        else -> false
    }

    /** The old-app updater ([OldAppUpdate]): com.replaybox 1.1.1 or newer, the one with the export. */
    fun oldAppUpdate(info: ApkInfo?): Boolean {
        if (info?.packageName != HandoffPackages.OLD) return false
        val version = info.versionName?.let(AppVersion::parse) ?: return false
        return version >= OldAppUpdate.EXPORT_VERSION
    }

    /** Reads [apk]'s package and version; null when it is not a parsable APK (cut, corrupt). */
    fun read(packages: PackageManager, apk: File): ApkInfo? =
        runCatching { packages.getPackageArchiveInfo(apk.path, 0) }.getOrNull()
            ?.let { ApkInfo(it.packageName, it.versionName) }
}
