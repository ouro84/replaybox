package com.replaybox.core.data

import android.content.Context

/**
 * The logo of each local page of France TV, read with its replay: the Direct has none for a regional
 * antenna, and no request is made for it alone. In the `replaybox_live` file, beside the Chaînes.
 */
class LocalLogos(context: Context) {
    private val prefs by lazy { context.getSharedPreferences("replaybox_live", Context.MODE_PRIVATE) }

    fun of(page: String): String? = prefs.getString(KEY + page, null)

    /** Whether [url] is new for [page]. */
    fun keep(page: String, url: String): Boolean {
        if (of(page) == url) return false
        prefs.edit().putString(KEY + page, url).apply()
        return true
    }

    private companion object {
        const val KEY = "logo:"
    }
}
