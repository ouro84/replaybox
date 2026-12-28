package com.replaybox.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper

/**
 * The network the device uses, told to [onChange] on the main thread between [start] and [stop]:
 * null without one, a new value when it changes. A Wi-Fi without internet still counts as one.
 * With [withheld], a network Android keeps from this app counts as none.
 */
internal class DefaultNetwork(
    context: Context,
    private val register: (ConnectivityManager, ConnectivityManager.NetworkCallback, Handler) -> Unit =
        ConnectivityManager::registerDefaultNetworkCallback,
    private val withheld: Boolean = false,
    private val onChange: (Any?) -> Unit,
) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var callback: Callback? = null

    fun start() {
        if (callback != null) return
        onChange(manager.activeNetwork)
        val added = Callback()
        try {
            register(manager, added, Handler(Looper.getMainLooper()))
            callback = added
        } catch (_: RuntimeException) {
            // Some Android 11 builds refuse it (SecurityException), and an app may have too many. Only
            // the timed attempts are left then: they must not wait for a network nobody will announce.
            onChange(UNKNOWN)
        }
    }

    fun stop() {
        val added = callback ?: return
        callback = null
        manager.unregisterNetworkCallback(added)
    }

    private inner class Callback : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null

        // Already posted when it was unregistered: too late.
        override fun onAvailable(network: Network) {
            if (callback !== this) return
            current = network
            onChange(network)
        }

        override fun onLost(network: Network) {
            // The old one of a switch may be lost after the new one came.
            if (callback !== this || (current != null && current != network)) return
            current = null
            onChange(null)
        }

        // Android 10 and later.
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            if (callback === this && withheld && network == current) onChange(if (blocked) null else network)
        }
    }

    private companion object {
        val UNKNOWN = Any()
    }
}
