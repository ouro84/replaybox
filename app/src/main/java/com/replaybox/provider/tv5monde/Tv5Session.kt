package com.replaybox.provider.tv5monde

import android.content.SharedPreferences

class Tv5Token(val value: String, val expiresAt: Long?)

class Tv5SavedSession(val deviceId: String, val token: Tv5Token?)

interface Tv5SessionStore {
    fun load(): Tv5SavedSession?
    fun save(session: Tv5SavedSession)
}

class InMemoryTv5SessionStore(private var session: Tv5SavedSession? = null) : Tv5SessionStore {
    override fun load(): Tv5SavedSession? = session
    override fun save(session: Tv5SavedSession) {
        this.session = session
    }
}

class Tv5Session(
    private val store: Tv5SessionStore,
    private val clock: () -> Long,
    private val signIn: suspend (deviceId: String) -> Tv5Token,
) {
    suspend fun token(refused: String? = null): String = TODO("TV5MONDE+")
}

class SharedPrefsTv5SessionStore(private val open: () -> SharedPreferences) : Tv5SessionStore {
    override fun load(): Tv5SavedSession? = TODO("TV5MONDE+")
    override fun save(session: Tv5SavedSession): Unit = TODO("TV5MONDE+")
}
