package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.yield
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class Tv5SessionTest {
    private val store = InMemoryTv5SessionStore()
    private var now = TV5_NOW.toEpochMilli()
    private val day = 24 * 3_600_000L
    private val devices = java.util.Collections.synchronizedList(ArrayList<String>())
    private var lasts: Long? = 30 * day
    private val open = CompletableDeferred<Unit>()

    /** A new process each time: only the store survives. */
    private fun session() = Tv5Session(store, { now }) { device ->
        open.await()
        devices += device
        Tv5Token("s${devices.size}", lasts?.let { now + it })
    }

    @Test
    fun `one sign-in for callers arriving together`() = blocking<Unit> {
        val session = session()
        coroutineScope {
            val callers = List(5) { async(Dispatchers.Default) { session.token() } }
            yield()
            open.complete(Unit)
            assertThat(callers.awaitAll().distinct()).containsExactly("s1")
        }
        assertThat(devices).hasSize(1)
    }

    @Test
    fun `callers refused the same session share the next one`() = blocking<Unit> {
        open.complete(Unit)
        val session = session()
        session.token()
        coroutineScope {
            assertThat(List(3) { async(Dispatchers.Default) { session.token(refused = "s1") } }.awaitAll().distinct()).containsExactly("s2")
        }
    }

    @Test
    fun `the session is kept until it ends, across processes, and the device id for good`() = blocking<Unit> {
        open.complete(Unit)
        assertThat(session().token()).isEqualTo("s1")
        now += 29 * day
        assertThat(session().token()).isEqualTo("s1")

        now += day - 60_000
        assertThat(session().token()).isEqualTo("s2")
        assertThat(devices.distinct()).hasSize(1)
    }

    @Test
    fun `a session without an end is good for a day`() = blocking<Unit> {
        open.complete(Unit)
        lasts = null
        val session = session()
        session.token()
        now += day / 2
        assertThat(session.token()).isEqualTo("s1")
        now += day / 2
        assertThat(session.token()).isEqualTo("s2")
    }

    @Test
    fun `a failed sign-in is told, and the next caller tries again`() = blocking<Unit> {
        var failing = true
        val session = Tv5Session(store, { now }) { if (failing) throw IOException("down") else Tv5Token("ok", now + day) }
        assertThrows(IOException::class.java) { blocking { session.token() } }
        failing = false
        assertThat(session.token()).isEqualTo("ok")
    }
}
