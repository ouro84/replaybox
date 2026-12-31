package com.replaybox.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.ShowId
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsLiveMarkStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `keeps the marks and the setting, empty at first`() {
        assertThat(SharedPrefsLiveMarkStore(context).read()).isEqualTo(LiveMarkState())

        val state = LiveMarkState(listOf(WaitingMark("anna", Airing(ShowId("s"), null, 1), "S", 2, 3)), setOf("anna"))
        SharedPrefsLiveMarkStore(context).write(state)

        assertThat(SharedPrefsLiveMarkStore(context).read()).isEqualTo(state)
    }
}
