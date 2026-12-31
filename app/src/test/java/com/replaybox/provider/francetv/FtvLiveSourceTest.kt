package com.replaybox.provider.francetv

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.fixture
import com.replaybox.core.model.Channel
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.StreamType
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.api.UnknownLiveChannelException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.Instant

/** Fixtures recorded on 2026-12-21: `generic/directs` (with and without the Chaîne images), k7; those of TV5MONDE and France 24 on 2026-12-31. */
class FtvLiveSourceTest {

    private val http = FakeHttp()
    private val clock = ServerClock({ 0 }, { 0 })
    private val source = FtvLiveSource("francetv", FtvHttp(http.client), clock)

    private fun channels(fixture: String = "ftv_directs.json") = blocking {
        http.enqueue(200, fixture)
        source.liveChannels()
    }

    @Test
    fun `lists the Chaines with their number, thematic channels left out`() {
        val channels = channels()

        assertThat(channels.map { Triple(it.id.value, it.name, it.number) }).containsExactly(
            Triple("france-2", "France 2", 2),
            Triple("france-3", "France 3", 3),
            Triple("france-4", "France 4", 4),
            Triple("france-5", "France 5", 5),
            Triple("arte", "Arte", 7),
            Triple("lcp", "LCP-Public Sénat", 8),
            Triple("franceinfo", "franceinfo", 16),
            Triple("tv5monde", "TV5MONDE", 26),
            Triple("france-24", "France 24", 27),
        ).inOrder()
        assertThat(http.requests.single().url.toString())
            .isEqualTo("https://api-mobile.yatta.francetv.fr/generic/directs?platform=apps")
    }

    @Test
    fun `the current programme has the Programme, the Episode, its times and image`() {
        assertThat(channels().first().now).isEqualTo(
            LiveProgramme(
                title = "Meurtres au paradis",
                subtitle = "S10 E9 - Noël aux Caraïbes",
                startAt = 1797889385_000,
                endAt = 1797894724_000,
                imageUrl = "https://medias.france.tv/JX_h6qKJjgebPTS9wQtrKT-hqBg/2500x1406/filters:quality(85)/n/u/a/phpwosaun.jpg",
                replay = LiveReplay(ShowId("ftv::france-2_meurtres-au-paradis"), EpisodeId("ftv::33983445-c5d4-4524-b82f-25e34fc03a6a")),
            ),
        )
    }

    @Test
    fun `a film, a partner and what has no Programme have nothing in the replay`() {
        val replays = channels().associate { it.id.value to it.now?.replay?.show?.value }

        assertThat(replays).containsExactly(
            "france-2", "ftv::france-2_meurtres-au-paradis",
            "france-3", null,
            "france-4", null,
            "france-5", "ftv::france-5_science-grand-format",
            "arte", null,
            "lcp", null,
            "franceinfo", "ftv::franceinfo_le-23h",
            "tv5monde", null,
            "france-24", null,
        )
    }

    @Test
    fun `an Episode title that repeats the title is left out`() {
        val byId = channels().associate { it.id.value to it.now }

        // A film without a Programme, a partner's film, and a Programme whose Épisode has its name.
        for ((id, title) in listOf(
            "france-3" to "Le crime est notre affaire",
            "arte" to "Dean Martin - King of Cool",
            "franceinfo" to "Le 23h info",
        )) {
            assertThat(byId.getValue(id)?.title).isEqualTo(title)
            assertThat(byId.getValue(id)?.subtitle).isNull()
        }
    }

    @Test
    fun `logo and image keep a TV-sized width`() {
        val france2 = channels("ftv_directs_logos.json").first()

        assertThat(france2.logoUrl)
            .isEqualTo("https://medias.france.tv/tv2YD3WsEHwdY7ySwWlfWGXzB2w/450x0/filters:quality(85)/a/c/h/phpi0hhca.png")
        assertThat(france2.now?.imageUrl).contains("/1024x576/")
    }

    @Test
    fun `LCP and Public Senat are one Chaine, whichever is on air`() {
        // Same si_id under two partners: « Public Sénat » at 22:35, « La Chaîne parlementaire » at 23:10.
        val lcp = channels("ftv_directs_logos.json").last()

        assertThat(lcp.id).isEqualTo(LiveChannelId("lcp"))
        assertThat(lcp.name).isEqualTo("LCP-Public Sénat")
        assertThat(lcp.now?.title).isEqualTo("GAL, au nom de la raison d'Etat")
    }

    @Test
    fun `an answer without items is a failure, not an empty Direct`() {
        http.enqueueBody(200, """{"label":"Directs"}""")

        assertThrows(FtvHttpException::class.java) { blocking { source.liveChannels() } }
    }

    @Test
    fun `each Flux is asked under the Chaine id and signed anew`() = blocking<Unit> {
        repeat(2) { n ->
            http.enqueue(200, "ftv_k7_live_france-2.json")
            http.enqueueBody(200, """{"url":"https://cdn.example/France_2.mpd?signature=$n"}""")
        }

        val first = source.liveStream(LiveChannelId("france-2"))
        val second = source.liveStream(LiveChannelId("france-2"))

        assertThat(first.manifestUrl).isEqualTo("https://cdn.example/France_2.mpd?signature=0")
        assertThat(second.manifestUrl).isEqualTo("https://cdn.example/France_2.mpd?signature=1")
        assertThat(first.type).isEqualTo(StreamType.DASH)
        assertThat(first.licenseUrl).isNull()
        assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/006194ea-117d-4bcf-94a9-153d999c59ae")
        assertThat(http.requests[1].url.host).isEqualTo("hdfauth.ftven.fr")
        assertThat(http.requests[1].url.queryParameter("url"))
            .isEqualTo("https://simulcast-b.ftven.fr/simulcast/France_2/dash_fr2/France_2.mpd")
    }

    @Test
    fun `Arte is HLS, under the partner id`() = blocking<Unit> {
        http.enqueue(200, "ftv_k7_live_arte.json")
        http.enqueueBody(200, """{"url":"https://cdn.example/arte.m3u8"}""")

        assertThat(source.liveStream(LiveChannelId("arte")).type).isEqualTo(StreamType.HLS)
        assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/7e3d129e-9c17-4d49-a25e-5e913ba91e35")
    }

    @Test
    fun `TV5MONDE has its programme on air`() {
        val now = channels().single { it.id.value == "tv5monde" }.now

        assertThat(now?.title).isEqualTo("Nous maigrirons ensemble")
        assertThat(now?.subtitle).isNull()
        assertThat(now?.startAt).isEqualTo(1797890880_000)
        assertThat(now?.endAt).isEqualTo(1797896760_000)
    }

    @Test
    fun `a partner's Programme is not one of France TV's, even with a path`() {
        http.enqueueBody(
            200,
            """{"items":[{"title":"Le 64'","si_id":"e1","broadcast_begin_date":1,"broadcast_end_date":2,
                "program":{"label":"64 minutes","program_path":"tv5-monde_64-minutes"},"channel":null,
                "partner":{"label":"TV5MONDE","si_id":"c2b61cd9-4923-44e9-820b-b7365734d507"}}]}""",
        )

        val now = blocking { source.liveChannels() }.single().now
        assertThat(now?.title).isEqualTo("64 minutes")
        assertThat(now?.replay).isNull()
    }

    @Test
    fun `France 24 has its programme on air, with no link to the replay`() {
        val now = channels().single { it.id.value == "france-24" }.now

        assertThat(now?.title).isEqualTo("Billet retour")
        assertThat(now?.subtitle).isEqualTo("Émission du lundi 21 décembre 2026")
        assertThat(now?.startAt).isEqualTo(1797891000_000)
        assertThat(now?.endAt).isEqualTo(1797892200_000)
        assertThat(now?.replay).isNull()
    }

    @Test
    fun `France 24 is DASH, under the partner id`() = blocking<Unit> {
        http.enqueue(200, "ftv_k7_live_france-24.json")
        http.enqueueBody(200, """{"url":"https://cdn.example/france-24.mpd"}""")

        assertThat(source.liveStream(LiveChannelId("france-24")).type).isEqualTo(StreamType.DASH)
        assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/da9e13f0-42f3-4618-9954-9f5b63e0fe1f")
    }

    @Test
    fun `TV5MONDE is DASH, under the partner id`() = blocking<Unit> {
        http.enqueue(200, "ftv_k7_live_tv5monde.json")
        http.enqueueBody(200, """{"url":"https://cdn.example/tv5monde.mpd"}""")

        assertThat(source.liveStream(LiveChannelId("tv5monde")).type).isEqualTo(StreamType.DASH)
        assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/c2b61cd9-4923-44e9-820b-b7365734d507")
    }

    @Test
    fun `none of the known Chaines among the items is a failure too`() {
        http.enqueueBody(200, """{"items":[{"title":"Multisports","channel":{"label":"Sport","si_id":"33a20612"}}]}""")

        assertThrows(FtvHttpException::class.java) { blocking { source.liveChannels() } }
    }

    @Test
    fun `the listing gives its Date to the clock`() {
        http.enqueueBody(200, fixture("ftv_directs.json"), mapOf("Date" to "Tue, 22 Dec 2026 12:57:01 GMT"))

        blocking { source.liveChannels() }

        assertThat(clock.now()).isEqualTo(Instant.parse("2026-12-22T12:57:01Z").toEpochMilli())
    }

    @Test
    fun `a Flux without a signature is a failure in Direct`() {
        for (answer in listOf("{}", """{"url":null}""", """{"url":" "}""")) {
            http.enqueue(200, "ftv_k7_live_france-2.json")
            http.enqueueBody(200, answer)

            assertThrows(FtvHttpException::class.java) { blocking { source.liveStream(LiveChannelId("france-2")) } }
        }
    }

    @Test
    fun `replay plays the unsigned manifest instead`() = blocking<Unit> {
        val replay = FtvProvider("france-2", Channel("france-2", "France 2"), FtvHttp(http.client))
        for (answer in listOf("{}", """{"url":null}""", """{"url":" "}""")) {
            http.enqueue(200, "ftv_k7_live_france-2.json")
            http.enqueueBody(200, answer)

            assertThat(replay.stream(EpisodeId("ftv::episode")).manifestUrl)
                .isEqualTo("https://simulcast-b.ftven.fr/simulcast/France_2/dash_fr2/France_2.mpd")
        }
    }

    private val bretagne = LiveChannelId("france-3-bretagne")

    private fun regional(
        choice: RegionChoice = RegionChoice(region = bretagne.value),
        ready: suspend () -> Unit = {},
        logo: (String) -> String? = { null },
    ) = FtvLiveSource("francetv", FtvHttp(http.client), clock, { choice }, ready, logo)

    @Test
    fun `the chosen region is listed after France 3, though France TV's list does not have it`() {
        http.enqueue(200, "ftv_directs.json")
        val source = regional(logo = { page -> "https://logo.example/$page.png" })

        val region = blocking { source.liveChannels() }.single { it.id == bretagne }

        assertThat(region).isEqualTo(
            LiveChannel(
                bretagne, "France 3 Bretagne", 28, "https://logo.example/france-3_bretagne.png", now = null,
                place = 3, antenna = LiveAntenna("France 3", "Bretagne"),
            ),
        )
        assertThat(source.directory.map { it.number }).contains(28)
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `without a region nothing changes`() {
        val source = regional(RegionChoice())
        http.enqueue(200, "ftv_directs.json")

        assertThat(blocking { source.liveChannels() }.map { it.number }).doesNotContain(28)
        assertThat(source.directory.map { it.number }).containsExactly(2, 3, 4, 5, 7, 8, 16, 26, 27)
        // A region this version does not know: chosen on a newer one.
        assertThat(regional(RegionChoice("france-3-lune")).directory).hasSize(9)
    }

    @Test
    fun `only the chosen region is offered, once the choice is read`() = blocking<Unit> {
        var chosen = RegionChoice()
        val source = FtvLiveSource("francetv", FtvHttp(http.client), clock, { chosen }, { chosen = RegionChoice(bretagne.value) })

        assertThat(source.offers(bretagne)).isTrue()
        assertThat(source.offers(LiveChannelId("france-3-alsace"))).isFalse()
        assertThat(source.offers(LiveChannelId("france-2"))).isTrue()

        chosen = RegionChoice(territory = "la1ere-mayotte")
        val later = FtvLiveSource("francetv", FtvHttp(http.client), clock, { chosen })
        assertThat(later.offers(LiveChannelId("la1ere-mayotte"))).isTrue()
        assertThat(later.offers(LiveChannelId("la1ere-guadeloupe"))).isFalse()
    }

    @Test
    fun `a region is HLS, asked under its own k7 id, even once another is chosen`() = blocking<Unit> {
        for (source in listOf(regional(), regional(RegionChoice("france-3-alsace")))) {
            http.enqueue(200, "ftv_k7_live_france-3-bretagne.json")
            http.enqueueBody(200, """{"url":"https://cdn.example/bretagne.m3u8"}""")

            assertThat(source.liveStream(bretagne).type).isEqualTo(StreamType.HLS)
        }
        assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/feb87a79-eccb-4091-bfe4-bdb1d07c585b")
        assertThat(http.requests[1].url.queryParameter("url"))
            .isEqualTo("https://simulcast-fr3regions-p.ftven.fr/simulcast/bretagne/hls_francedomtom_bretagne/master.m3u8")
    }

    private val mayotte = LiveChannelId("la1ere-mayotte")

    @Test
    fun `a territory that France TV broadcasts here is listed last, asked once`() {
        http.enqueue(200, "ftv_directs.json")
        http.enqueue(200, "ftv_k7_live_mayotte-1ere.json")
        val source = regional(RegionChoice(bretagne.value, mayotte.value), logo = { page -> "https://logo.example/$page.png" })

        val channels = blocking { source.liveChannels() }

        assertThat(channels.single { it.id == mayotte }).isEqualTo(
            LiveChannel(
                mayotte, "Mayotte La 1ère", 29, "https://logo.example/la1ere_mayotte.png", now = null,
                place = 29, antenna = LiveAntenna("La 1ère", "Mayotte"),
            ),
        )
        assertThat(channels.map { it.number }).containsAtLeast(28, 29)
        assertThat(source.directory.map { it.number }).containsAtLeast(28, 29)
        assertThat(http.requests.map { it.url.encodedPath })
            .containsExactly("/generic/directs", "/videos/f108af4a-a82a-4637-a008-c74713036565").inOrder()
    }

    @Test
    fun `a territory refused here is left out, the others stay`() {
        http.enqueue(200, "ftv_directs.json")
        http.enqueue(422, "ftv_k7_live_geoblocked_guadeloupe-1ere.json")

        val numbers = blocking { regional(RegionChoice(bretagne.value, "la1ere-guadeloupe")).liveChannels() }.map { it.number }

        assertThat(numbers).containsAtLeast(2, 3, 28)
        assertThat(numbers).doesNotContain(29)
    }

    @Test
    fun `an answer that says nothing of the rights keeps the territory`() {
        val source = regional(RegionChoice(territory = mayotte.value))
        // 2022: not to be downloaded.
        for (answer in listOf<FakeHttp.() -> Unit>({ enqueueBody(500, "") }, { enqueueOffline() }, { enqueueBody(422, """{"code":2022}""") }, { enqueueBody(422, "<html>") })) {
            http.enqueue(200, "ftv_directs.json")
            http.answer()

            assertThat(blocking { source.liveChannels() }.map { it.number }).contains(29)
        }
    }

    @Test(timeout = 20_000)
    fun `a slow answer on the territory does not hold the Direct`() {
        val slow = http.client.newBuilder().apply {
            interceptors().add(0) { chain ->
                if (chain.request().url.host == "k7.ftven.fr") {
                    while (!chain.call().isCanceled()) Thread.sleep(5)
                    throw IOException("Canceled")
                }
                chain.proceed(chain.request())
            }
        }.build()
        http.enqueue(200, "ftv_directs.json")
        val source = FtvLiveSource("francetv", FtvHttp(slow), clock, { RegionChoice(territory = mayotte.value) }, territoryWithinMs = 100)

        assertThat(blocking { source.liveChannels() }.map { it.number }).containsAtLeast(2, 29)
    }

    @Test
    fun `a Flux refused to this country says so, in Direct and in replay`() {
        val refused = "ftv_k7_live_geoblocked_guadeloupe-1ere.json"
        val replay = FtvProvider("france-2", Channel("france-2", "France 2"), FtvHttp(http.client))
        for (ask in listOf<suspend () -> Unit>({ regional().liveStream(LiveChannelId("la1ere-guadeloupe")) }, { replay.stream(EpisodeId("ftv::episode")) })) {
            http.enqueue(422, refused)
            val error = assertThrows(ContentUnavailableException::class.java) { blocking { ask() } }
            assertThat(error.reason).isEqualTo(ContentUnavailableException.Reason.GEOBLOCKED)
        }
        http.enqueue(500, refused)
        assertThrows(FtvHttpException::class.java) { blocking { regional().liveStream(LiveChannelId("la1ere-guadeloupe")) } }
    }

    @Test
    fun `a Chaine of another source is refused without a request`() {
        assertThrows(UnknownLiveChannelException::class.java) { blocking { source.liveStream(LiveChannelId("lci")) } }
        assertThat(http.requests).isEmpty()
    }
}
