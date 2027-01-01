package com.replaybox.provider.rmc

import com.replaybox.core.model.Episode
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import java.time.Instant

data class RmcTile(
    val id: ShowId,
    val title: String,
    val synopsis: String?,
    val portrait: String?,
    val square: String?,
    val landscape: String?,
    val genres: Set<Genre>?,
    val broadcastAt: Instant?,
    val availableUntil: Instant?,
)

data class RmcRail(val title: String, val tiles: List<RmcTile>, val shown: Int, val total: Int, val more: String?)

class RmcProgramme(val show: Show, val seasons: List<Season>) {
    fun episodes(season: SeasonId): List<Episode> = TODO()
}

object RmcParsers {
    const val ID_PREFIX = "rmc:"

    fun rails(body: String): List<RmcRail> = TODO()

    fun programme(id: ShowId, body: String, now: Instant): RmcProgramme = TODO()

    fun seconds(text: String): Int? = TODO()

    fun showOf(season: SeasonId): ShowId = TODO()
}
