package com.replaybox.provider.api

import com.google.common.truth.Truth.assertThat
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

class ServerClockTest {

    private val realStart = Instant.parse("2026-12-22T12:57:01Z").toEpochMilli()
    private var elapsed = 5_000L

    /** Device clock error. */
    private var shift = 0L
    private val real get() = realStart + elapsed
    private val clock = ServerClock({ real + shift }, { elapsed })

    private fun headers(at: Long, age: Int? = null): Headers {
        val date = DateTimeFormatter.RFC_1123_DATE_TIME
            .format(Instant.ofEpochMilli(at).truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC))
        return if (age == null) headersOf("Date", date) else headersOf("Date", date, "Age", "$age")
    }

    @Test
    fun `without a Date header it is the device clock`() {
        shift = 20 * MINUTE

        clock.answered(headersOf("Cache-Control", "max-age=60"))

        assertThat(clock.now()).isEqualTo(real + shift)
    }

    @Test
    fun `a device wrong by minutes, either way, follows the server and goes on`() {
        for (error in listOf(-2 * MINUTE, 20 * MINUTE)) {
            shift = error
            clock.answered(headers(real))
            elapsed += 7 * MINUTE

            assertThat(clock.now()).isEqualTo(real)
        }
    }

    @Test
    fun `a small difference leaves the device clock alone`() {
        shift = -20_000
        clock.answered(headers(real))
        assertThat(clock.now()).isEqualTo(real + shift)

        // A listing cached for 280 s without an Age header, and a right device clock.
        val cached = ServerClock({ real }, { elapsed })
        cached.answered(headers(real - 280_000))
        assertThat(cached.now()).isEqualTo(real)
    }

    @Test
    fun `Age is added, and the latest time heard wins over a stale one`() {
        shift = 20 * MINUTE
        clock.answered(headers(real - 280_000, age = 280))
        assertThat(clock.now()).isEqualTo(real)

        clock.answered(headers(real - 280_000))
        assertThat(clock.now()).isEqualTo(real)
    }

    @Test
    fun `a device clock set right is used again`() {
        shift = 20 * MINUTE
        clock.answered(headers(real))
        shift = 400

        assertThat(clock.now()).isEqualTo(real + 400)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
