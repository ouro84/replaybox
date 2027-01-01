package com.replaybox.app.sync

import android.content.Context
import androidx.room.InvalidationTracker
import androidx.room.RoomDatabase
import com.replaybox.core.sync.SyncStatusStore

/** The Synchro's status on this device (plain prefs: a date and a flag, nothing personal). */
class SharedPrefsSyncStatusStore(context: Context) : SyncStatusStore {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override var lastSyncAt: Long?
        get() = if (prefs.contains(KEY_LAST_SYNC)) prefs.getLong(KEY_LAST_SYNC, 0) else null
        set(value) {
            prefs.edit().apply { if (value == null) remove(KEY_LAST_SYNC) else putLong(KEY_LAST_SYNC, value) }.apply()
        }

    override var paused: Boolean
        get() = prefs.getBoolean(KEY_PAUSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PAUSED, value).apply()
        }

    private companion object {
        const val FILE = "replaybox_sync"
        const val KEY_LAST_SYNC = "last_sync_at"
        const val KEY_PAUSED = "paused"
    }
}

/**
 * Calls [onWrite] after any write to the tables the Sync document holds (Profiles, their settings,
 * Progression, pins, « À suivre » dismissals), from Room's invalidation tracker: no write path to
 * hook one by one. The Sync's own writes land here too; the orchestrator sees they changed nothing.
 */
fun watchSyncedTables(db: RoomDatabase, onWrite: () -> Unit) {
    db.invalidationTracker.addObserver(
        object : InvalidationTracker.Observer(SYNCED_TABLES) {
            override fun onInvalidated(tables: Set<String>) = onWrite()
        },
    )
}

private val SYNCED_TABLES = arrayOf("profiles", "profile_settings", "profile_regions", "progress", "favorites", "up_next_dismissals")
