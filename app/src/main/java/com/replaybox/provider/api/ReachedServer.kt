package com.replaybox.provider.api

import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Whether a call got as far as a server: without that, its failure is the box's network
 * ([UnreachableException]), not the Chaîne's. One per request, as its tag.
 */
internal class ReachedServer : EventListener() {
    @Volatile var made = false
        private set

    // Each new attempt starts from nothing: OkHttp drops a dead connection and dials again.
    override fun dnsStart(call: Call, domainName: String) { made = false }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { made = false }
    override fun secureConnectStart(call: Call) { made = true }
    override fun connectionAcquired(call: Call, connection: Connection) { made = true }

    companion object {
        /** [client], telling each request's own [ReachedServer]. */
        fun listenedBy(client: OkHttpClient): OkHttpClient =
            client.newBuilder().eventListenerFactory { it.request().tag(ReachedServer::class.java) ?: EventListener.NONE }.build()
    }
}
