package com.replaybox.provider.api

import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * In the context of work nobody is waiting for (CatalogStore.refreshPinned). A Provider whose calls
 * must stay few holds this work back, and never what the viewer asks for.
 */
object BackgroundWork : AbstractCoroutineContextElement(BackgroundWork.Key) {
    object Key : CoroutineContext.Key<BackgroundWork>

    fun isIn(context: CoroutineContext): Boolean = context[Key] != null
}

/** Background work put off by its Provider, without a request: no news about the Chaîne (Santé records nothing). */
class RefreshPausedException(message: String) : IOException(message)
