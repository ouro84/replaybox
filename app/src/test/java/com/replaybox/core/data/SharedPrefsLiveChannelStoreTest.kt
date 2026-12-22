package com.replaybox.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsLiveChannelStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("replaybox_live", Context.MODE_PRIVATE)
    private val store = SharedPrefsLiveChannelStore(context)

    private val arte = LiveChannel(LiveChannelId("arte"), "Arte", 7, "https://logo.example/arte.png", now = null)
    private val lcp = LiveChannel(LiveChannelId("lcp"), "LCP-Public Sénat", 8, logoUrl = null, now = null)

    @Test
    fun `keeps id, name, number and logo, never the programme`() {
        val programme = LiveProgramme("Dean Martin", null, 1, 2, "https://image.example/dean.jpg")

        store.write(mapOf("francetv" to listOf(arte.copy(now = programme), lcp)))

        assertThat(SharedPrefsLiveChannelStore(context).read()).isEqualTo(mapOf("francetv" to listOf(arte, lcp)))
        assertThat(prefs.all.values.single() as String).doesNotContain("Dean Martin")
    }

    @Test
    fun `nothing stored, or an unreadable text, is an empty list`() {
        assertThat(store.read()).isEmpty()

        for (text in listOf("{", "[]", """{"francetv":[{"id":"arte"}]}""")) {
            prefs.edit().putString("channels", text).commit()
            assertThat(store.read()).isEmpty()
        }
    }
}
