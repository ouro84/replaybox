package com.replaybox.core.download

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LicenceRulesTest {
    private val hour = 3_600_000L
    private fun record(end: Long?, licence: String? = "AQI=") = DownloadRecord(
        "x::1", "s", "P", "E", owners = listOf("foyer"), addedAt = 0, completedAt = 1,
        source = DownloadSource("https://h/m.mpd", false, listOf("0.0.0"), licence = licence, licenceEndsAt = end),
    )

    @Test fun `ended at its last second`() {
        assertThat(LicenceRules.ended(record(24 * hour), 24 * hour - 1)).isFalse()
        assertThat(LicenceRules.ended(record(24 * hour), 24 * hour)).isTrue()
    }

    @Test fun `without an end it never ends and is never asked again`() {
        for (record in listOf(record(null), record(null, licence = null))) {
            assertThat(LicenceRules.ended(record, Long.MAX_VALUE)).isFalse()
            assertThat(LicenceRules.due(record, Long.MAX_VALUE)).isFalse()
        }
    }

    @Test fun `asked again under 12 hours`() {
        assertThat(LicenceRules.due(record(24 * hour), 12 * hour)).isFalse()
        assertThat(LicenceRules.due(record(24 * hour), 12 * hour + 1)).isTrue()
        assertThat(LicenceRules.due(record(24 * hour), 30 * hour)).isTrue()
    }

    @Test fun `neither before the file is whole nor after a refusal`() {
        assertThat(LicenceRules.due(record(hour).copy(completedAt = null), 0)).isFalse()
        assertThat(LicenceRules.due(record(hour).copy(failure = DownloadFailure.REFUSED), 0)).isFalse()
    }
}
