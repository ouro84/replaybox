package com.replaybox.provider.tv5monde

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.Provider

class Tv5Provider(
    private val http: Tv5Http = Tv5Http(),
    private val sessionStore: Tv5SessionStore = InMemoryTv5SessionStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Provider {
    override val channel: Channel = Channel(CHANNEL_ID, "TV5MONDE+")
    override suspend fun shows(genre: Genre?): List<Show> = TODO("TV5MONDE+")
    override suspend fun seasons(show: ShowId): List<Season> = TODO("TV5MONDE+")
    override suspend fun episodes(season: SeasonId?): List<Episode> = TODO("TV5MONDE+")
    override suspend fun search(query: String): List<Show> = TODO("TV5MONDE+")
    override suspend fun stream(episode: EpisodeId): Stream = TODO("TV5MONDE+")

    companion object {
        const val CHANNEL_ID = "tv5mondeplus"
    }
}
