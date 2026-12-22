package com.replaybox.provider.francetv

import com.replaybox.core.model.Stream

/** From a `si_id` (an Épisode, or a Chaîne in Direct) to its Flux: k7, then the hdfauth signature. */
internal class FtvFluxResolver(private val http: FtvHttp) {

    /**
     * When hdfauth gives no URL, the manifest is used unsigned if [unsignedFallback], else the
     * resolution fails: replay tries it, a live manifest without a signature answers 403.
     */
    suspend fun resolve(siId: String, unsignedFallback: Boolean): Stream {
        val flux = FtvParsers.streamFromK7(http.k7(siId))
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
}
