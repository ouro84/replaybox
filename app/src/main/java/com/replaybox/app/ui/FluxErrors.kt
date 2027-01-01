package com.replaybox.app.ui

internal fun isFluxRefusal(error: Throwable): Boolean = false

internal fun fluxErrorText(error: Throwable): String = error.message ?: "error"
