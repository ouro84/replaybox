package com.replaybox.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
class DefaultNetworkTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val told = mutableListOf<Any?>()
    private val network = DefaultNetwork(context, told::add)

    private fun callback() = shadowOf(manager).networkCallbacks.single()

    @Test
    fun `it tells the network at the start, then each change`() {
        network.start()
        val callback = callback()
        val wifi: Network = ShadowNetwork.newInstance(7)
        val ethernet: Network = ShadowNetwork.newInstance(8)
        callback.onAvailable(wifi)
        callback.onAvailable(ethernet)
        // The Wi-Fi goes once Ethernet has taken over.
        callback.onLost(wifi)
        callback.onLost(ethernet)
        assertThat(told).containsExactly(manager.activeNetwork, wifi, ethernet, null).inOrder()
    }

    @Test
    fun `stopped, it leaves no callback and hears nothing more`() {
        network.start()
        network.start()
        val callback = callback()
        told.clear()
        network.stop()
        network.stop()
        callback.onAvailable(ShadowNetwork.newInstance(7))
        callback.onLost(ShadowNetwork.newInstance(7))
        assertThat(shadowOf(manager).networkCallbacks).isEmpty()
        assertThat(told).isEmpty()
        network.start()
        assertThat(shadowOf(manager).networkCallbacks).hasSize(1)
    }
}
