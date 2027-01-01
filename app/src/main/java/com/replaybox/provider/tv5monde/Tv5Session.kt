package com.replaybox.provider.tv5monde

import android.content.Context
import android.content.SharedPreferences
import com.replaybox.core.account.EncryptedPrefs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** What the anonymous sign-in gives. Not a data class: [value] must not come out of a toString. */
class Tv5Token(val value: String, val expiresAt: Long?)

/** The anonymous session as the device keeps it; [deviceId] is made by the app and says nothing of the device. */
class Tv5SavedSession(val deviceId: String, val token: Tv5Token?)

interface Tv5SessionStore {
    fun load(): Tv5SavedSession?
    fun save(session: Tv5SavedSession)
}

class InMemoryTv5SessionStore(private var session: Tv5SavedSession? = null) : Tv5SessionStore {
    @Synchronized override fun load(): Tv5SavedSession? = session

    @Synchronized override fun save(session: Tv5SavedSession) {
        this.session = session
    }
}

/**
 * The anonymous session every Flux of TV5MONDE+ needs (SPEC « Provider TV5MONDE+ »): kept until it ends,
 * 30 days, app restarts included. One sign-in at a time: callers arriving meanwhile take its session.
 */
class Tv5Session(
    private val store: Tv5SessionStore,
    private val clock: () -> Long,
    private val signIn: suspend (deviceId: String) -> Tv5Token,
) {
    private val lock = Mutex()
    private var held: Tv5SavedSession? = null

    /** The session to send; [refused] is the one TV5MONDE+ just refused, never given again. */
    suspend fun token(refused: String? = null): String = lock.withLock {
        val known = held ?: store.load()
        known?.token?.takeIf { it.value != refused && isGood(it) }?.let {
            held = known
            return@withLock it.value
        }
        val deviceId = known?.deviceId ?: UUID.randomUUID().toString()
        val token = signIn(deviceId)
        // Without an end, a day: TV5MONDE+ refusing it earlier renews it as well.
        val kept = Tv5Token(token.value, token.expiresAt ?: (clock() + NO_END_MS))
        held = Tv5SavedSession(deviceId, kept).also(store::save)
        kept.value
    }

    private fun isGood(token: Tv5Token): Boolean = (token.expiresAt ?: 0) - clock() > MARGIN_MS

    private companion object {
        /** An Épisode started just before the end still asks for its licence. */
        const val MARGIN_MS = 60L * 60 * 1000
        const val NO_END_MS = 24L * 60 * 60 * 1000
    }
}

/**
 * Device store, apart from the accounts: no backup, no Synchro, no local handoff. A file that cannot be
 * read or written (Keystore) costs one more sign-in, never a Flux.
 */
class SharedPrefsTv5SessionStore(private val open: () -> SharedPreferences) : Tv5SessionStore {
    constructor(context: Context) : this({ EncryptedPrefs.open(context.applicationContext, FILE_NAME) })

    private val prefs: SharedPreferences? by lazy { runCatching(open).getOrNull() }

    override fun load(): Tv5SavedSession? = runCatching {
        prefs?.let { prefs ->
            val token = prefs.getString(TOKEN, null)?.let { Tv5Token(it, prefs.getLong(EXPIRES_AT, 0)) }
            prefs.getString(DEVICE, null)?.let { Tv5SavedSession(it, token) }
        }
    }.getOrNull()

    override fun save(session: Tv5SavedSession) {
        runCatching {
            prefs?.edit()?.putString(DEVICE, session.deviceId)
                ?.putString(TOKEN, session.token?.value)?.putLong(EXPIRES_AT, session.token?.expiresAt ?: 0)?.apply()
        }
    }

    private companion object {
        const val FILE_NAME = "replaybox_tv5monde_session"
        const val DEVICE = "deviceId"
        const val TOKEN = "token"
        const val EXPIRES_AT = "expiresAt"
    }
}
