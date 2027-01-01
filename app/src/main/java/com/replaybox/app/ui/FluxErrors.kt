package com.replaybox.app.ui

import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.tv5monde.Tv5HttpException

/** Whether the Chaîne refused the Flux: never asked again without the viewer (SPEC « Provider Arte »). */
internal fun isFluxRefusal(error: Throwable): Boolean = when (error) {
    is ArteHttpException -> error.isRefusal
    is Tv5HttpException -> error.isRefusal
    else -> false
}

/** What the player says of a Flux that failed; blank for its generic line, « HTTP 503 » saying nothing here. */
internal fun fluxErrorText(error: Throwable): String = when (error) {
    is ArteHttpException, is Tv5HttpException -> ""
    else -> error.message ?: "error"
}
