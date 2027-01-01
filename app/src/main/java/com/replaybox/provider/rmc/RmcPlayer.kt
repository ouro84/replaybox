package com.replaybox.provider.rmc

import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.m6.M6Parsers
import com.replaybox.provider.m6.M6Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The player answer of RMC+ and the account it needs: the same for the Direct and for an Épisode. */
internal object RmcPlayer {

    private val json = Json { ignoreUnknownKeys = true }

    /** The parser's own error quotes the answer, which may hold a play token. */
    fun parse(body: String): JsonElement =
        runCatching { json.parseToJsonElement(body) }.getOrNull() ?: throw RmcHttpException(200, "answer is not JSON")

    /** The Flux of a player answer, null when it has no `video`. [name] is for the errors. */
    fun stream(answer: JsonElement, name: String, type: StreamType): Stream? {
        val video = M6Parsers.get(answer, "video") as? JsonObject ?: return null
        val manifest = M6Parsers.str(video, "stream", type.name.lowercase()) ?: throw unusable(name, "no $type")
        val drm = M6Parsers.get(video, "drm") as? JsonObject ?: return Stream(manifest, type)
        return Stream(
            manifestUrl = manifest,
            type = type,
            licenseUrl = M6Parsers.str(drm, "widevine", "license_server_url") ?: throw unusable(name, "no Widevine licence"),
            // The same licence service as M6+'s.
            licenseHeaders = mapOf(M6Provider.LICENSE_TOKEN_HEADER to (M6Parsers.str(drm, "play_token") ?: throw unusable(name, "no play token"))),
            licenseResponseField = M6Provider.LICENSE_RESPONSE_FIELD,
        )
    }

    /**
     * What [ask] gets with the account's [token]. A refusal (null, a 401, a 403) renews the token once;
     * the same token is not sent twice.
     */
    suspend fun withToken(token: suspend (refused: String?) -> String?, name: String, ask: suspend (token: String) -> Stream?): Stream {
        val first = token(null) ?: throw notSignedIn()
        orNullIfRefused { ask(first) }?.let { return it }
        val renewed = token(first) ?: throw notSignedIn()
        return renewed.takeIf { it != first }?.let { orNullIfRefused { ask(it) } }
            ?: throw AccountException(AccountFailure.NOT_ALLOWED, "RMC+ gives no Flux for $name")
    }

    private suspend fun orNullIfRefused(ask: suspend () -> Stream?): Stream? = try {
        ask()
    } catch (error: RmcHttpException) {
        if (error.code == 401 || error.code == 403) null else throw error
    }

    private fun notSignedIn() = AccountException(AccountFailure.NOT_SIGNED_IN, "RMC+ account not signed in")

    private fun unusable(name: String, what: String) = AccountException(AccountFailure.SERVICE, "RMC+ player of $name: $what")
}
