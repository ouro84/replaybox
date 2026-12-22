package com.replaybox.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannelId
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsLastLiveChannelStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = SharedPrefsLastLiveChannelStore(context)

    @Test
    fun `keeps one Chaîne per Profile, and forgets the ones no longer given`() {
        assertThat(store.read()).isEmpty()

        store.write(mapOf("foyer" to LiveChannelId("arte"), "anna" to LiveChannelId("lci")))
        assertThat(SharedPrefsLastLiveChannelStore(context).read())
            .containsExactly("foyer", LiveChannelId("arte"), "anna", LiveChannelId("lci"))

        store.write(mapOf("foyer" to LiveChannelId("arte")))
        assertThat(SharedPrefsLastLiveChannelStore(context).read()).containsExactly("foyer", LiveChannelId("arte"))
    }

    @Test
    fun `a value that is not a Chaîne is ignored`() {
        context.getSharedPreferences("replaybox_last_live", Context.MODE_PRIVATE).edit()
            .putInt("foyer", 3).putString("anna", "arte").commit()

        assertThat(store.read()).containsExactly("anna", LiveChannelId("arte"))
    }
}
