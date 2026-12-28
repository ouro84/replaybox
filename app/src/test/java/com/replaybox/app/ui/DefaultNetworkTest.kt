package com.replaybox.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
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
    private var handler: Handler? = null

    /** Robolectric only knows the call without a handler. */
    private val network = DefaultNetwork(
        context,
        register = { manager, callback, on ->
            handler = on
            manager.registerDefaultNetworkCallback(callback)
        },
        onChange = { told += it },
    )

    private fun callback() = shadowOf(manager).networkCallbacks.single()

    @Test
    fun `it tells the network at the start, then each change`() {
        network.start()
        assertThat(handler?.looper).isEqualTo(Looper.getMainLooper())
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

    @Test
    fun `a network withheld from the app counts as none, only for who asks`() {
        val offline = DefaultNetwork(context, register = { manager, callback, _ -> manager.registerDefaultNetworkCallback(callback) }, withheld = true) { told += it }
        val wifi: Network = ShadowNetwork.newInstance(7)
        for ((watcher, expected) in listOf(offline to listOf(wifi, null, wifi), network to listOf(wifi))) {
            watcher.start()
            val callback = callback()
            told.clear()
            callback.onAvailable(wifi)
            callback.onBlockedStatusChanged(wifi, true)
            callback.onBlockedStatusChanged(wifi, false)
            assertThat(told).containsExactlyElementsIn(expected).inOrder()
            watcher.stop()
        }
    }

    @Test
    fun `refused by the system, it counts as a network, for the timed attempts`() {
        val refused = DefaultNetwork(context, register = { _, _, _ -> throw SecurityException("does not belong to") }, onChange = { told += it })
        refused.start()
        assertThat(told).hasSize(2)
        assertThat(told.last()).isNotNull()
        assertThat(told.last()).isNotEqualTo(manager.activeNetwork)
        refused.stop()
        assertThat(shadowOf(manager).networkCallbacks).isEmpty()
    }
}
