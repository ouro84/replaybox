package com.replaybox.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.robolectric.RobolectricTestRunner
import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ReplayboxApplication
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The real [Providers] of a device without a readable account: there is no Keystore here. The app is
 * attached, not created, so nothing of its start runs.
 */
@RunWith(RobolectricTestRunner::class)
class ProvidersTest {

    @Before
    fun attach() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReflectionHelpers.callInstanceMethod<Any?>(
            Application::class.java, ReplayboxApplication(), "attach", ClassParameter.from(Context::class.java, context),
        )
    }

    @Test
    fun `what needs an account is not listed without one`() {
        val listed = Providers.all.map { it.channel.id }

        assertThat(listed).containsAtLeast("tf1", "france-2", "arte", "tv5mondeplus")
        assertThat(listed).containsNoneOf("rmcplus", "m6", "w9")
    }
}
