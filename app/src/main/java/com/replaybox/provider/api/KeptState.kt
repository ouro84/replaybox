package com.replaybox.provider.api

import android.content.Context
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.KSerializer

/** A small state a Provider keeps on the device: a new process goes on from it. */
interface KeptState<T : Any> {
    fun load(): T
    fun save(state: T)
}

class InMemoryState<T : Any>(@Volatile private var state: T) : KeptState<T> {
    override fun load(): T = state

    override fun save(state: T) {
        this.state = state
    }
}

/** Device store: the SharedPreferences file [file]. [empty] when it holds nothing readable. */
class SharedPrefsState<T : Any>(
    context: Context,
    file: String,
    private val serializer: KSerializer<T>,
    private val empty: T,
) : KeptState<T> {
    private val prefs by lazy { context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE) }

    override fun load(): T =
        prefs.getString(KEY, null)?.let { runCatching { FtvJson.json.decodeFromString(serializer, it) }.getOrNull() } ?: empty

    override fun save(state: T) {
        prefs.edit().putString(KEY, FtvJson.json.encodeToString(serializer, state)).apply()
    }

    private companion object {
        const val KEY = "ledger"
    }
}
