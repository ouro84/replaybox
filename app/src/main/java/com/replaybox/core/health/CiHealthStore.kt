package com.replaybox.core.health

import android.content.Context

/** The last `healthcheck.json` received, so that a cold start knows what is down before any network. */
interface CiHealthStore {
    fun read(): String?

    fun write(body: String)
}

/** Plain SharedPreferences (`replaybox_ci_health` file): a public file, nothing of the user's. */
class SharedPrefsCiHealthStore(context: Context) : CiHealthStore {
    private val prefs by lazy { context.getSharedPreferences("replaybox_ci_health", Context.MODE_PRIVATE) }

    override fun read(): String? = prefs.getString(KEY, null)

    override fun write(body: String) = prefs.edit().putString(KEY, body).apply()

    private companion object {
        const val KEY = "body"
    }
}
