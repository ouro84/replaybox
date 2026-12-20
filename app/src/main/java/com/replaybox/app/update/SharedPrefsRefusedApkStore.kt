package com.replaybox.app.update

import android.content.Context

/**
 * [RefusedApkStore] in the plain prefs file `replaybox_update`, one pair of keys per updater
 * ([name]): a refused release stays refused across starts, until another one is published.
 */
class SharedPrefsRefusedApkStore(context: Context, private val name: String) : RefusedApkStore {
    private val prefs = context.getSharedPreferences("replaybox_update", Context.MODE_PRIVATE)

    override fun refused(version: AppVersion, size: Long): Boolean =
        prefs.getString("${name}_refused_version", null) == version.toString() &&
            prefs.getLong("${name}_refused_size", -1L) == size

    override fun markRefused(version: AppVersion, size: Long) {
        // apply(): a write lost to a kill costs one more download of that release, no more.
        prefs.edit()
            .putString("${name}_refused_version", version.toString())
            .putLong("${name}_refused_size", size)
            .apply()
    }
}
