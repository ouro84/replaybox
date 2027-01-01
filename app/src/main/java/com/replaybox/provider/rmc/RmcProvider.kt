package com.replaybox.provider.rmc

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

@Suppress("unused", "UNUSED_PARAMETER")
class RmcProvider(
    http: RmcHttp,
    token: suspend (refused: String?) -> String?,
    localSearch: suspend (String) -> List<Show>,
    clock: () -> Long = System::currentTimeMillis,
) : Provider {
    override val channel: Channel = Channel("", "")

    override suspend fun shows(genre: Genre?): List<Show> = TODO()

    override suspend fun seasons(show: ShowId): List<Season> = TODO()

    override suspend fun episodes(season: SeasonId?): List<Episode> = TODO()

    override suspend fun search(query: String): List<Show> = TODO()

    override suspend fun stream(episode: EpisodeId): Stream = TODO()

    companion object {
        const val CHANNEL_ID = "rmcplus"
    }
}
