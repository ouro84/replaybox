package com.replaybox.provider.rmc

import okhttp3.OkHttpClient

class RmcHttpException(val code: Int, message: String) : Exception(message)

class RmcHttp(private val client: OkHttpClient = defaultClient()) {
    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient()
    }
}
