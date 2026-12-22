package com.replaybox.core.health

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Last night's CI check, read from the public `status` branch (SPEC
 * §Health-check). The body is kept in memory and in [store], and refetched when
 * older than [REFRESH_MS] or left by an earlier process; a failed fetch keeps
 * the previous body (the 48 h rule of [CiHealthParser] ages it out). Runs on
 * [Dispatchers.IO] with a 5 s call timeout so Paramètres never waits on it.
 */
class CiHealthSource(
    private val client: OkHttpClient = defaultClient(),
    private val url: String = URL,
    private val clock: () -> Long = System::currentTimeMillis,
    private val store: CiHealthStore? = null,
) {

    @Volatile private var body: String? = null

    /** When [body] came from the network; null before, whatever [store] had. */
    @Volatile private var fetchedAt: Long? = null

    /** One request at a time: Home's start and Paramètres may ask together. */
    private val fetching = Mutex()

    /** Parsed from what is already in memory, without network: for the first frame. */
    fun cached(): Map<String, CiHealth> = CiHealthParser.parse(body, clock())

    suspend fun health(): Map<String, CiHealth> {
        refresh()
        return cached()
    }

    /** The Direct's results, one per Chaîne; none without an answer, now or earlier. */
    suspend fun live(): List<CiLiveHealth> {
        refresh()
        return CiHealthParser.parseLive(body, clock())
    }

    /** [live] without network; reads the disk. */
    fun storedLive(): List<CiLiveHealth> = CiHealthParser.parseLive(body ?: store?.read(), clock())

    private suspend fun refresh() {
        fetching.withLock {
            val last = fetchedAt
            // Below 0 the device clock was set back since.
            if (last == null || clock() - last !in 0..REFRESH_MS) withContext(Dispatchers.IO) { ask() }
        }
    }

    private fun ask() {
        val answer = fetch()
        if (answer == null) {
            if (body == null) body = store?.read()
            return
        }
        body = answer
        fetchedAt = clock()
        store?.write(answer)
    }

    private fun fetch(): String? = runCatching {
        client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    }.getOrNull()

    companion object {
        const val URL = "https://raw.githubusercontent.com/ouro84/replaybox/status/healthcheck.json"
        const val REFRESH_MS = 10 * 60_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }
}
