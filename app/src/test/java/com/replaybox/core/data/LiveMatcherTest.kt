package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.Provider
import org.junit.Test
import java.io.IOException
import java.time.Instant

/** Issue #110: only what is certain, by the ids and times measured in SPEC « Du Direct au replay ». */
class LiveMatcherTest {
    private val channel = LiveChannelId("w9")
    private var now = 1_000_000_000_000L
    private val hour = 3_600_000L
    private val dao = FakeCatalogDao()
    private val catalog = CatalogStore(dao, clock = { now })

    private fun matcher(provider: Provider, guide: LiveReplay? = null) =
        LiveMatcher(catalog, { listOf("ch") }, { provider }) { _, _ -> guide }

    private fun onAir(replay: LiveReplay?) = LiveProgramme("On air", null, startAt = 500, endAt = 900, imageUrl = null, replay = replay)

    private fun list(vararg shows: Pair<String, String>) = blocking {
        dao.putListing("ch", shows.map { (id, title) -> show(id, title) }, now)
    }

    private fun aired(id: String, at: Long) = episode(id, "s:1").copy(broadcastAt = Instant.ofEpochMilli(at))

    private val season = Season(SeasonId("s:1"), ShowId("s"), 1, "Saison 1")

    @Test
    fun `a listed Programme, with its own title and its Episode by time`() = blocking {
        list("s" to "Red One")

        assertThat(matcher(FakeProvider()).match(channel, onAir(LiveReplay(ShowId("s")))))
            .isEqualTo(LiveMatch(ShowId("s"), "Red One", Airing(ShowId("s"), null, 500)))
    }

    @Test
    fun `nothing without an id, nor for a Programme without a page, whatever the title`() = blocking {
        list("s" to "On air")

        assertThat(matcher(FakeProvider()).match(channel, onAir(null))).isNull()
        assertThat(matcher(FakeProvider()).match(channel, onAir(LiveReplay(ShowId("other"))))).isNull()
    }

    @Test
    fun `the id of the catalogue wins over the one on air`() = blocking {
        list("m6:m6replay:7" to "NCIS")
        val provider = FakeProvider(sameShow = { a, b -> a.value.substringAfterLast(':') == b.value.substringAfterLast(':') })

        val match = matcher(provider).match(channel, onAir(LiveReplay(ShowId("m6:live:7"), hasEpisode = false)))

        assertThat(match).isEqualTo(LiveMatch(ShowId("m6:m6replay:7"), "NCIS", null))
    }

    @Test
    fun `an unlisted Programme with a page of its own, named by its Chaine, else by the Direct`() = blocking {
        val named = FakeProvider(unlisted = mapOf("a" to "RC"), titles = mapOf("RC" to "Westend Girl"))
        val unnamed = FakeProvider(unlisted = mapOf("a" to "a"))
        val replay = LiveReplay(ShowId("a"), EpisodeId("e"))

        assertThat(matcher(named, guide = replay).match(channel, onAir(null)))
            .isEqualTo(LiveMatch(ShowId("RC"), "Westend Girl", Airing(ShowId("RC"), EpisodeId("e"), 500)))
        assertThat(matcher(unnamed).match(channel, onAir(replay))?.showTitle).isEqualTo("On air")
    }

    @Test
    fun `a guide that fails gives nothing`() = blocking {
        val matcher = LiveMatcher(catalog, { listOf("ch") }, { FakeProvider() }) { _, _ -> throw IOException("down") }

        assertThat(matcher.match(channel, onAir(null))).isNull()
    }

    @Test
    fun `the Episode is the one first broadcast at that time, or the one with that id`() = blocking {
        val provider = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(aired("old", 400), aired("new", 500)))
        val matcher = matcher(provider)

        assertThat(matcher.episode(Airing(ShowId("s"), null, 500), hour)?.id?.value).isEqualTo("new")
        assertThat(matcher.episode(Airing(ShowId("s"), EpisodeId("old"), 500), hour)?.id?.value).isEqualTo("old")
        assertThat(provider.seasonsCalls).isEqualTo(1)
    }

    @Test
    fun `two Episodes at the same time are not certain`() = blocking {
        val provider = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(aired("a", 500), aired("b", 500)))

        assertThat(matcher(provider).episode(Airing(ShowId("s"), null, 500), hour)).isNull()
    }

    @Test
    fun `an Episode not there yet is looked for again only once the page is old enough`() = blocking {
        val before = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(aired("old", 400)))
        val after = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(aired("old", 400), aired("new", 500)))
        val airing = Airing(ShowId("s"), null, 500)

        assertThat(matcher(before).episode(airing, hour)).isNull()
        assertThat(matcher(after).episode(airing, hour)).isNull()
        assertThat(after.seasonsCalls).isEqualTo(0)
        now += hour
        assertThat(matcher(after).episode(airing, hour)?.id?.value).isEqualTo("new")
    }

    @Test
    fun `a Saison never read counts as a page not read`() = blocking {
        dao.putSeasons("s", listOf(season), now)
        val provider = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(aired("new", 500)))

        assertThat(matcher(provider).episode(Airing(ShowId("s"), null, 500), hour)?.id?.value).isEqualTo("new")
    }

    @Test
    fun `a page that cannot be read gives nothing`() = blocking {
        val provider = FakeProvider(seasonsError = IOException("down"))

        assertThat(matcher(provider).episode(Airing(ShowId("s"), null, 500), hour)).isNull()
    }
}
