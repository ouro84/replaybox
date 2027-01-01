package com.replaybox.provider.tv5monde

import com.replaybox.core.model.Episode
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import java.time.Instant

class Tv5Page(val shows: List<Show>, val total: Int)

class Tv5Season(val season: Season, val episodes: List<Episode>)

object Tv5Parsers {
    const val ID_PREFIX = "tv5:"

    fun showOf(season: SeasonId): ShowId = TODO("TV5MONDE+")
    fun page(text: String, now: Instant): Tv5Page = TODO("TV5MONDE+")
    fun search(text: String, now: Instant): List<Show> = TODO("TV5MONDE+")
    fun programme(text: String, show: ShowId, now: Instant): List<Tv5Season> = TODO("TV5MONDE+")
    fun session(text: String): Tv5Token = TODO("TV5MONDE+")
    fun stream(text: String): Stream = TODO("TV5MONDE+")
    fun reason(text: String): String? = TODO("TV5MONDE+")
}
