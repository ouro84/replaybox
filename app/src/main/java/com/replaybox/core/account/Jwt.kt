package com.replaybox.core.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/** Reads the claims a Provider account needs from a JWT, without verifying it (the server does). */
object Jwt {

    /** `exp` claim of the JWT payload, in epoch ms; null when unparsable. */
    fun expiry(token: String): Long? = instant(token, "exp")

    /** From `iat` to `exp`, in ms, free of the device's date; null when either is missing. */
    fun lifetime(token: String): Long? {
        val end = expiry(token) ?: return null
        val start = instant(token, "iat") ?: return null
        return (end - start).takeIf { it > 0 }
    }

    private fun instant(token: String, claim: String): Long? = runCatching {
        val payload = token.split('.')[1]
        val decoded = Base64.getUrlDecoder().decode(payload.trimEnd('='))
        val claims = Json.parseToJsonElement(decoded.decodeToString()) as? JsonObject ?: return@runCatching null
        (claims[claim] as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { (it * 1000).toLong() }
    }.getOrNull()
}
