package com.replaybox.core.health

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannelId
import org.junit.Test

class LiveVisibilityTest {

    private val night = 1_000 * HOUR
    private val morning = night + 6 * HOUR

    private fun ci(state: HealthState, checkedAt: Long? = night) = CiHealth(state, null, null, checkedAt)

    private val ko = ci(HealthState.KO)
    private val ok = ci(HealthState.OK)

    @Test
    fun `hidden when the probe failed and nothing played here since`() {
        assertThat(LiveVisibility.hidden(ko, lastLocalSuccess = null, now = morning)).isTrue()
        assertThat(LiveVisibility.hidden(ko, lastLocalSuccess = night - 1, now = morning)).isTrue()
    }

    @Test
    fun `a success on this device since the probe keeps it`() {
        assertThat(LiveVisibility.hidden(ko, lastLocalSuccess = night, now = morning)).isFalse()
        assertThat(LiveVisibility.hidden(ko, lastLocalSuccess = night + 1, now = morning)).isFalse()
    }

    @Test
    fun `only a KO hides`() {
        assertThat(LiveVisibility.hidden(ok, null, morning)).isFalse()
        assertThat(LiveVisibility.hidden(ci(HealthState.UNKNOWN), null, morning)).isFalse()
        assertThat(LiveVisibility.hidden(null, null, morning)).isFalse()
    }

    @Test
    fun `a result of 48 h or more, undated or from the future hides nothing`() {
        assertThat(LiveVisibility.hidden(ko, null, night + 48 * HOUR - 1)).isTrue()
        assertThat(LiveVisibility.hidden(ko, null, night + 48 * HOUR)).isFalse()
        assertThat(LiveVisibility.hidden(ci(HealthState.KO, checkedAt = null), null, morning)).isFalse()
        assertThat(LiveVisibility.hidden(ko, null, night - 1)).isFalse()
    }

    private fun live(id: String, group: String, health: CiHealth) = CiLiveHealth(LiveChannelId(id), group, health)

    private fun hiddenIds(vararg live: CiLiveHealth, played: Map<String, Long> = emptyMap()) =
        LiveVisibility.hiddenChannels(live.toList(), { played[it.value] }, morning).map { it.value }

    @Test
    fun `hides the Chaines that are down, unless they played here`() {
        assertThat(
            hiddenIds(
                live("france-2", "francetv", ok),
                live("france-3", "francetv", ko),
                live("arte", "francetv", ko),
                live("tf1", "tf1", ok),
                live("lci", "tf1", ko),
                played = mapOf("arte" to night + HOUR),
            ),
        ).containsExactly("france-3", "lci")
    }

    @Test
    fun `every Chaine of a source down the same night hides none of them`() {
        assertThat(
            hiddenIds(
                live("france-2", "francetv", ko),
                live("france-3", "francetv", ko),
                live("tf1", "tf1", ok),
                live("lci", "tf1", ko),
            ),
        ).containsExactly("lci")
    }

    @Test
    fun `a Chaine missing from the listing is not hidden, the app's own listing says it`() {
        val unlisted = CiHealth(HealthState.KO, "liveChannels", null, night)

        assertThat(LiveVisibility.hidden(unlisted, null, morning)).isFalse()
        // Still a KO: it does not lift the rule on a whole source down.
        assertThat(hiddenIds(live("tf1", "tf1", unlisted), live("lci", "tf1", ko))).isEmpty()
    }

    @Test
    fun `no result hides nothing`() {
        assertThat(hiddenIds()).isEmpty()
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
