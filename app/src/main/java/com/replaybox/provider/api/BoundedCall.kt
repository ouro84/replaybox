package com.replaybox.provider.api

/** How long one request may take, body included. Per try: a retry starts again from nothing. */
object Deadlines {
    const val REQUEST_MS = 20_000L

    /** A page of several MB (a TF1 Index page, a France TV Programme), on a slow line. */
    const val BIG_PAGE_MS = 60_000L
}
