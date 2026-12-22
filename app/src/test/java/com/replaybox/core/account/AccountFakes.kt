package com.replaybox.core.account

import java.util.Base64

class MemoryCredentials(var pair: Pair<String, String>? = null) : StoredCredentials {
    override fun read() = pair
    override fun save(email: String, password: String) { pair = email to password }
    override fun clear() { pair = null }
}

/** An unsigned made-up JWT with these dates, in epoch seconds. [name] makes it one of a kind. */
fun fakeJwt(name: String, iat: Long?, exp: Long): String {
    val claims = """{"jti":"$name",${iat?.let { "\"iat\":$it," }.orEmpty()}"exp":$exp}"""
    return "header." + Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray()) + ".signature"
}
