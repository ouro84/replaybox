package com.replaybox.core.profile

import android.content.Context

/** Which Profile this device shows: remembered per device, never synced (ROADMAP « Profils »). */
interface ProfileSelection {
    fun currentId(): String?
    fun select(id: String)
}

/** Plain SharedPreferences (`profiles` file): an id, nothing sensitive. */
class SharedPrefsProfileSelection(context: Context) : ProfileSelection {
    private val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    override fun currentId(): String? = prefs.getString(KEY_CURRENT, null)

    override fun select(id: String) {
        prefs.edit().putString(KEY_CURRENT, id).apply()
    }

    /** [select], on disk when it returns; false when the write failed. */
    fun selectNow(id: String): Boolean = prefs.edit().putString(KEY_CURRENT, id).commit()

    companion object {
        /** Device-wide Profile prefs: the current Profile and one-shot startup flags. */
        const val PREFS_FILE = "profiles"
        private const val KEY_CURRENT = "current"
    }
}
