package com.replaybox.provider.tf1

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.CatalogueIndex
import com.replaybox.provider.api.Provider
import com.replaybox.provider.api.ProgrammeMemo

/**
 * TF1+ provider, one instance per TF1 group Chaîne ([Tf1Channels.GROUP]). The listing is the
 * Chaîne's slice of the shared TF1 Index ([index]); search is local over the Index
 * ([localSearch]) and falls back to TF1's remote search when it answers null (Index not
 * fetched yet). Seasons, Épisodes and Flux are Chaîne-independent. Flux resolution follows
 * the wat.tv chain of yt-dlp (mediainfocombo, anonymous, no DRM). When a TF1
 * account is configured (tokenProvider), the Flux carries a Bearer token and
 * DRM-protected fictions resolve with their Widevine license.
 */
class Tf1Provider(
    private val http: Tf1Http = Tf1Http(),
    private val tokenProvider: (suspend (refused: String?) -> String?)? = null,
    // Injected so the provider also runs on a plain JVM (nightly health-check, CI).
    private val log: (String) -> Unit = { message -> android.util.Log.w(TAG, message) },
    override val channel: Channel = Tf1Channels.GROUP.first(),
    private val index: CatalogueIndex = tf1CatalogueIndex(http),
    private val localSearch: (suspend (String) -> List<Show>?)? = null,
    // Fallback anchor of TF1's relative `remainingDays` when a page has no server instant.
    private val clock: java.time.Clock = java.time.Clock.systemUTC(),
) : Provider {

    private val replayCache = ProgrammeMemo<ShowId, List<Tf1Parsers.ReplayVideo>>()

    override suspend fun shows(genre: Genre?): List<Show> {
        val shows = index.shows(channel.id)
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    override suspend fun seasons(show: ShowId): List<Season> {
        val videos = loadReplayVideos(show)
        return Tf1Parsers.seasonsFromVideos(show, videos)
    }

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        if (season == null) {
            throw IllegalArgumentException("TF1 episodes(season=null) requires a program slug in the season id")
        }
        val showId = ShowId(season.value.substringBefore(Tf1Parsers.SEPARATOR))
        val videos = loadReplayVideos(showId)
        return Tf1Parsers.episodesFromVideos(season, showId, videos)
    }

    override suspend fun search(query: String): List<Show> {
        localSearch?.invoke(query)?.let { return it }
        // Local search runs from 1 character; the remote fallback keeps TF1's own minimum.
        if (query.trim().length < REMOTE_SEARCH_MIN_CHARS) return emptyList()
        val root = http.graphql(Tf1QueryIds.SEARCH_PROGRAMS, http.searchProgramsVariables(query.trim()))
        return Tf1Parsers.showsFromSearch(root)
    }

    override suspend fun stream(episode: EpisodeId): Stream {
        val showSlug = episode.value.substringBefore(Tf1Parsers.SEPARATOR)
        val videoSlug = episode.value.substringAfter(Tf1Parsers.SEPARATOR)
        val root = http.graphql(
            Tf1QueryIds.VIDEO_BY_SLUG,
            http.videoBySlugVariables(showSlug, videoSlug),
        )
        val detail = Tf1Parsers.videoDetail(root)
            ?: throw StreamResolutionException(
                Tf1Parsers.Delivery.Failure(null, null, "Episode not found", false, false),
            )
        if (detail.type != null && detail.type != Tf1Parsers.REPLAY_TYPE) {
            throw StreamResolutionException(
                Tf1Parsers.Delivery.Failure(null, null, "Not a REPLAY episode", false, false),
            )
        }
        val mediaId = detail.streamId
            ?: throw StreamResolutionException(
                Tf1Parsers.Delivery.Failure(null, null, "No internal media id", false, false),
            )

        var lastFailure: Tf1Parsers.Delivery.Failure? = null
        var token: String? = null
        for (attempt in 0 until 2) {
            token = tokenProvider?.invoke(token)
            try {
                val delivery = Tf1Parsers.delivery(http.mediainfo(mediaId, token))
                when (delivery) {
                    is Tf1Parsers.Delivery.Ok -> return Tf1Parsers.streamFrom(delivery)
                    is Tf1Parsers.Delivery.Failure -> {
                        lastFailure = delivery
                        log(
                            "delivery refused mediaId=$mediaId attempt=$attempt code=${delivery.httpDeliveryCode}" +
                                " error=${delivery.errorCode} desc=${delivery.description} geo=${delivery.geoBlocked}" +
                                " accountOrDrm=${delivery.accountOrDrm} withToken=${token != null}",
                        )
                        // A new token does not move the device to another country.
                        if (tokenProvider == null || delivery.geoBlocked) throw StreamResolutionException(delivery)
                    }
                }
            } catch (error: Tf1HttpException) {
                log("mediainfo HTTP ${error.message}")
                if (tokenProvider == null || attempt > 0) throw error
            }
        }
        throw StreamResolutionException(
            lastFailure ?: Tf1Parsers.Delivery.Failure(null, null, "TF1 delivery failed", false, false),
        )
    }

    private suspend fun loadReplayVideos(show: ShowId): List<Tf1Parsers.ReplayVideo> {
        replayCache.get(show)?.let { return it }
        val collected = LinkedHashMap<String, Tf1Parsers.ReplayVideo>()
        // TF1 reads `offset` as a page index (items offset*limit until (offset+1)*limit),
        // not as an item index — measured 2026-11-06, see SPEC §TF1.
        var pageIndex = 0
        var total = Int.MAX_VALUE
        while (pageIndex * Tf1Http.PAGE_LIMIT < minOf(total, MAX_VIDEOS)) {
            val page = Tf1Parsers.replayPage(
                http.graphql(
                    Tf1QueryIds.PROGRAM_BY_SLUG,
                    http.programVideosVariables(show.value, pageIndex, Tf1Http.PAGE_LIMIT),
                ),
                clock.instant(),
            )
            total = page.total
            page.videos.forEach { collected.putIfAbsent(it.slug, it) }
            // A page of avant-premières only is filtered to nothing but is not the last page.
            if (page.itemCount == 0) break
            pageIndex++
        }
        val videos = collected.values.toList()
        replayCache.put(show, videos)
        return videos
    }

    private companion object {
        const val MAX_VIDEOS = 1000
        const val TAG = "Tf1Provider"

        /** SPEC §Recherche: TF1's remote searchPrograms (Index not stored yet) from 3 characters. */
        const val REMOTE_SEARCH_MIN_CHARS = 3
    }
}
