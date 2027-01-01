package com.replaybox.provider.api

import com.replaybox.core.data.CatalogStore
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream

/**
 * Cache-first decorator (ADR 0002). Catalog reads go through the Room store;
 * search and Flux resolution stay live — search hits the Chaîne directly and
 * manifests are signed, short-lived, never cached.
 */
class CachedProvider(
    private val inner: Provider,
    private val store: CatalogStore,
) : Provider {

    override val channel: com.replaybox.core.model.Channel get() = inner.channel

    override val listingMaxAgeMs: Long get() = inner.listingMaxAgeMs

    override val listsRecentOnly: Boolean get() = inner.listsRecentOnly

    override val keepsUnlistedPins: Boolean get() = inner.keepsUnlistedPins

    override fun homeOf(show: ShowId): String = inner.homeOf(show)

    override val searchesRemotely: Boolean get() = inner.searchesRemotely

    override val searchSource: Any get() = inner.searchSource

    /** The network Provider behind the cache, for forced refreshes. */
    val origin: Provider get() = inner

    override suspend fun shows(genre: Genre?): List<Show> = store.shows(inner, genre)

    override suspend fun listing(): Listing = inner.listing()

    override suspend fun refineListing(): Listing? = inner.refineListing()

    override suspend fun currentId(show: ShowId): ShowId = inner.currentId(show)

    override suspend fun knownTitle(show: ShowId): String? = inner.knownTitle(show)

    override suspend fun show(id: ShowId): Show? = inner.show(id)

    override fun isSameShow(a: ShowId, b: ShowId): Boolean = inner.isSameShow(a, b)

    override suspend fun unlistedId(show: ShowId): ShowId? = inner.unlistedId(show)

    override suspend fun seasons(show: ShowId): List<Season> = store.seasons(inner, show)

    override suspend fun episodes(season: SeasonId?): List<Episode> = store.episodes(inner, season)

    override suspend fun search(query: String): List<Show> = inner.search(query)

    override suspend fun stream(episode: EpisodeId): Stream = inner.stream(episode)
}
