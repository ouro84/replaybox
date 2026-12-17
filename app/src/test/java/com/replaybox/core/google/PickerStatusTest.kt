package com.replaybox.core.google

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Play services statuses the account picker answers, as the Synchronisation page words them. */
class PickerStatusTest {

    @Test
    fun `a build Google doesn't know is told apart from the account`() {
        // DEVELOPER_ERROR (10): no Android OAuth client for the package and signing SHA-1.
        assertThat(PickerStatus.failure(10, null)).isEqualTo(GoogleFailure.NOT_REGISTERED)
        // The same cause under another code (INTERNAL_ERROR here), named in the message.
        assertThat(PickerStatus.failure(8, "8: UNREGISTERED_ON_API_CONSOLE")).isEqualTo(GoogleFailure.NOT_REGISTERED)
        assertThat(PickerStatus.failure(8, "8: internal error")).isEqualTo(GoogleFailure.SERVICE)
    }

    @Test
    fun `other statuses keep their meaning`() {
        assertThat(PickerStatus.failure(7, null)).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(PickerStatus.failure(16, null)).isEqualTo(GoogleFailure.DENIED)
        assertThat(PickerStatus.failure(4, null)).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(PickerStatus.failure(17, null)).isEqualTo(GoogleFailure.PLAY_SERVICES_UNAVAILABLE)
        assertThat(PickerStatus.failure(13, null)).isEqualTo(GoogleFailure.SERVICE)
    }
}
