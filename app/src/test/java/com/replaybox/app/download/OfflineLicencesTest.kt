package com.replaybox.app.download

import androidx.media3.common.C
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflineLicencesTest {
    @Test fun `24 h from TF1+, no end from M6+`() {
        assertThat(OfflineLicences.endsAt(86_398, now = 1_000)).isEqualTo(86_399_000)
        assertThat(OfflineLicences.endsAt(Long.MAX_VALUE, now = 1_000)).isNull()
        assertThat(OfflineLicences.endsAt(C.TIME_UNSET, now = 1_000)).isNull()
        assertThat(OfflineLicences.endsAt(0, now = 1_000)).isEqualTo(1_000)
    }
}
