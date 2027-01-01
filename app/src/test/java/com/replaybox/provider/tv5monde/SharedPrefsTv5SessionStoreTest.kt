package com.replaybox.provider.tv5monde

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** The encrypted file itself needs a Keystore: a plain one stands for it here. */
@RunWith(AndroidJUnit4::class)
class SharedPrefsTv5SessionStoreTest {
    private fun store() = SharedPrefsTv5SessionStore {
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("test", Context.MODE_PRIVATE)
    }

    @Test
    fun `keeps the session, nothing at first`() {
        assertThat(store().load()).isNull()

        store().save(Tv5SavedSession("device", Tv5Token("token", 42)))

        val kept = store().load()!!
        assertThat(listOf(kept.deviceId, kept.token?.value, kept.token?.expiresAt)).containsExactly("device", "token", 42L).inOrder()
    }

    @Test
    fun `a file that cannot be opened costs a sign-in, never a Flux`() {
        val broken = SharedPrefsTv5SessionStore { throw java.security.KeyStoreException("lost key") }

        broken.save(Tv5SavedSession("device", Tv5Token("token", 42)))

        assertThat(broken.load()).isNull()
    }
}
