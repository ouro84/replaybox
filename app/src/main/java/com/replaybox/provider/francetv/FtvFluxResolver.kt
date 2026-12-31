package com.replaybox.provider.francetv

import com.replaybox.core.model.Stream
import com.replaybox.provider.api.ContentUnavailableException
import kotlinx.serialization.json.JsonObject

/** France TV has no right to show this where the device is (SPEC « Mon territoire »). */
internal val FtvHttpException.refusedHere: Boolean get() = code == 422 && refusal == 2009

/** From a `si_id` (an Épisode, or a Chaîne in Direct) to its Flux: k7, then the hdfauth signature. */
internal class FtvFluxResolver(private val http: FtvHttp) {

    /**
     * When hdfauth gives no URL, the manifest is used unsigned if [unsignedFallback], else the
     * resolution fails: replay tries it, a live manifest without a signature answers 403.
     */
    suspend fun resolve(siId: String, unsignedFallback: Boolean): Stream {
        val flux = FtvParsers.streamFromK7(answer(siId))
        val signed = FtvParsers.signedUrl(http.sign(flux.manifestUrl, flux.signBase))
            ?: flux.manifestUrl.takeIf { unsignedFallback }
            ?: throw FtvHttpException("hdfauth response has no url")
        return Stream(
            manifestUrl = signed,
            type = flux.type,
            subtitleUrl = flux.subtitleUrl,
            subtitleLanguage = flux.subtitleLanguage,
        )
    }

    private suspend fun answer(siId: String): JsonObject = try {
        http.k7(siId)
    } catch (error: FtvHttpException) {
        throw if (error.refusedHere) ContentUnavailableException(ContentUnavailableException.Reason.GEOBLOCKED) else error
    }
}
