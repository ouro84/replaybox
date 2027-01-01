package com.replaybox.provider.api

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Tags a request of a [watching] client and tells whether it got as far as a server: without that, its
 * failure is the box's network ([UnreachableException]).
 */
class ServerReached : EventListener() {
    @Volatile var made = false
        private set

    // Each new attempt starts from nothing: OkHttp drops a dead connection and dials again.
    override fun dnsStart(call: Call, domainName: String) { made = false }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { made = false }
    override fun secureConnectStart(call: Call) { made = true }
    override fun connectionAcquired(call: Call, connection: okhttp3.Connection) { made = true }

    companion object {
        fun watching(client: OkHttpClient): OkHttpClient =
            client.newBuilder().eventListenerFactory { it.request().tag(ServerReached::class.java) ?: NONE }.build()
    }
}
