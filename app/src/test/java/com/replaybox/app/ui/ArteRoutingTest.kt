package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.provider.api.ContentUnavailableException.Reason
import org.junit.Test

class ArteRoutingTest {

    @Test
    fun `arte ids go to Arte, the others where they went`() {
        for (id in listOf("arte:RC-014095", "arte:098037-001-A", "arte:RC-014095:2")) {
            assertThat(groupOfId(id)).isEqualTo(ProviderGroups.ARTE)
        }
        assertThat(groupOfId("RC-014095")).isEqualTo(ProviderGroups.TF1)
        assertThat(groupOfId("m6:1")).isEqualTo(ProviderGroups.M6)
        assertThat(groupOfId("ftv::1")).isEqualTo(ProviderGroups.FRANCETV)
        assertThat(ProviderGroups.byId(ProviderGroups.ARTE)?.channelIds).containsExactly("arte")
    }

    @Test
    fun `each reason has its own sentence`() {
        val texts = Reason.values().associateWith(::unavailableText)
        assertThat(texts.values).containsNoDuplicates()
        assertThat(texts[Reason.EXPIRED]).isEqualTo(R.string.player_error_expired)
        assertThat(texts[Reason.NOT_YET_AVAILABLE]).isEqualTo(R.string.player_error_not_yet)
        assertThat(texts[Reason.GEOBLOCKED]).isEqualTo(R.string.player_error_geoblocked)
        assertThat(texts[Reason.AGE_SLOT]).isEqualTo(R.string.player_error_age_slot)
    }
}
