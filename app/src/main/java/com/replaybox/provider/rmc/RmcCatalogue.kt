package com.replaybox.provider.rmc

import com.replaybox.core.model.Show
import java.time.Instant

object RmcCatalogue {
    const val MAX_REQUESTS = 0
    val PAGES: List<String> = emptyList()

    fun lists(rails: List<RmcRail>, max: Int): List<RmcRail> = TODO()

    fun shows(rails: List<RmcRail>, now: Instant): List<Show> = TODO()
}
