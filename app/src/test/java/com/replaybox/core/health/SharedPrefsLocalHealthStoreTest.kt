package com.replaybox.core.health

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.health.LocalHealthStore.Kind
import com.replaybox.core.model.LiveChannelId
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsLocalHealthStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("replaybox_health", Context.MODE_PRIVATE)
    private val store = SharedPrefsLocalHealthStore(context)

    @Test
    fun `the Direct goes beside the replay keys, which keep their names and values`() {
        store.record("francetv", Kind.CATALOGUE, ok = true, error = null, at = 1, source = "france-2")
        store.record("francetv", Kind.STREAM, ok = true, error = null, at = 2, source = "france-2")
        val replay = prefs.all
        val badge = store.read("francetv")

        store.record("francetv", Kind.LIVE, ok = false, error = "IOException", at = 3, source = "france-2")

        assertThat(replay.keys).containsExactly("francetv|catalogue|france-2", "francetv|stream")
        assertThat(prefs.all).containsAtLeastEntriesIn(replay)
        assertThat(store.read("francetv")).isEqualTo(badge)
        assertThat(Health.localState(badge)).isEqualTo(HealthState.OK)
    }

    @Test
    fun `the last success of a Chaine survives its failures and a restart`() {
        store.record("tf1", Kind.LIVE, ok = true, error = null, at = 10, source = "lci")
        store.record("tf1", Kind.LIVE, ok = false, error = "IOException", at = 20, source = "lci")

        assertThat(SharedPrefsLocalHealthStore(context).readLive(LiveChannelId("lci")))
            .isEqualTo(LiveHealth(Outcome(false, 20, "IOException"), lastSuccessAt = 10))
        assertThat(store.readLive(LiveChannelId("arte"))).isEqualTo(LiveHealth(null, null))
    }
}
