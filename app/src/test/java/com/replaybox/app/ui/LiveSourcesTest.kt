package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.account.fakeJwt
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.data.LiveChannelStore
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.fixture
import com.replaybox.core.health.InMemoryLocalHealthStore
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.HealthTrackingLiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.m6.M6Auth
import com.replaybox.provider.m6.M6AuthResponse
import com.replaybox.provider.m6.M6AuthTransport
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.M6Live
import com.replaybox.provider.rmc.RmcAuth
import com.replaybox.provider.rmc.RmcHttp
import com.replaybox.provider.rmc.RmcLive
import com.replaybox.provider.tf1.Tf1Auth
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1Live
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

/** The app's own wiring: which Chaînes come and go with which account, down to a Flux. */
class LiveSourcesTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tf1Store = MemoryCredentials()
    private val m6Store = MemoryCredentials()
    private val rmcStore = MemoryCredentials()
    private val tf1Login = FakeHttp()
    private val rmcLogin = FakeHttp()

    /** Refuses every password when true. */
    private var refused = false

    /** Refuses every sign-in with this Gigya code. */
    private var refusedCode: Int? = null
    private var m6Logins = 0
    private var m6Tokens = 0

    private val m6Transport = M6AuthTransport { request ->
        val path = request.url.encodedPath
        when {
            path.endsWith("/accounts.login") -> {
                m6Logins++
                M6AuthResponse(200, refusedCode?.let { """{"errorCode":$it}""" } ?: fixture(if (refused) "m6_auth_login_error_shape.json" else "m6_auth_login_shape.json"))
            }
            path.endsWith("/getJwt") -> M6AuthResponse(200, """{"token":"${fakeJwt("m6", 1_800_000_000, 1_800_001_800)}"}""")
            else -> M6AuthResponse(200, """{"token":"upfront-${++m6Tokens}"}""")
        }
    }
    private val tf1Auth = Tf1Auth(tf1Store, scope, tf1Login.client, elapsed = { 0 }, wallClock = { 0 })
    private val rmcAuth = RmcAuth(rmcStore, scope, rmcLogin.client, elapsed = { 0 }, wallClock = { 0 })
    private val m6Auth = M6Auth(m6Store, scope, { "device" }, m6Transport, elapsed = { 0 }, wallClock = { 0 }, log = {})

    private val ftv = FakeHttp()
    private val tf1 = FakeHttp()
    private val m6 = FakeHttp()
    private val rmc = FakeHttp()
    private val ready = CompletableDeferred<Unit>()
    private var region = RegionChoice()
    private val regionsReady = CompletableDeferred<Unit>()
    private val sources = liveSourcesOf(
        FtvHttp(ftv.client), Tf1Http(tf1.client), M6Http(m6.client), RmcHttp(rmc.client), ServerClock({ 0 }, { 0 }),
        { tf1Auth }, { m6Auth }, { rmcAuth }, ready::await,
        { region }, regionsReady::await, { page -> "https://logo.example/$page.png" },
    )

    @After
    fun tearDown() = scope.cancel()

    private val someone = "someone@example.test" to "pw-123456"

    private fun listed(groupId: String): List<String> = runBlocking {
        when (groupId) {
            ProviderGroups.TF1 -> tf1.enqueue(200, "tf1_lives.json")
            ProviderGroups.RMC -> rmc.enqueue(200, "rmc_direct_page.json")
            else -> m6.enqueue(200, "m6_live_logos.json")
        }
        sources.single { it.groupId == groupId }.liveChannels().map { it.id.value }
    }

    private fun catalog() = LiveCatalog(
        sources,
        object : LiveChannelStore {
            override fun read() = emptyMap<String, List<LiveChannel>>()
            override fun write(channels: Map<String, List<LiveChannel>>) = Unit
        },
        scope,
        { 0 },
        { 0 },
    )

    @Test
    fun `France TV lists the region of the Profile, once it is read`() = runBlocking<Unit> {
        ftv.enqueue(200, "ftv_directs.json")
        val listing = async(Dispatchers.Unconfined) { sources.single { it.groupId == "francetv" }.liveChannels() }
        region = RegionChoice(region = "france-3-bretagne")
        regionsReady.complete(Unit)

        val bretagne = listing.await().single { it.number == 28 }
        assertThat(bretagne.name).isEqualTo("France 3 Bretagne")
        assertThat(bretagne.logoUrl).isEqualTo("https://logo.example/france-3_bretagne.png")
    }

    @Test
    fun `each account opens its own Chaines`() {
        ready.complete(Unit)
        assertThat(sources.map { it.groupId }).containsExactly("francetv", "tf1", "m6", "rmc").inOrder()
        assertThat(listed("tf1")).containsExactly("lci")

        m6Store.pair = someone
        assertThat(listed("tf1")).containsExactly("lci")
        assertThat(listed("m6")).containsExactly("m6", "w9", "gulli", "6ter")

        tf1Store.pair = someone
        assertThat(listed("tf1")).containsExactly("tf1", "tmc", "tfx", "lci", "novo19", "tf1-series-films", "l-equipe")

        assertThat(listed("rmc")).containsExactly("bfm-tv")
        rmcLogin.enqueueBody(200, """{"AuthenticationResult":{"AccessToken":"${fakeJwt("rmc", 1_800_000_000, 1_800_003_600)}"}}""")
        runBlocking { rmcAuth.signIn(someone.first, someone.second) }
        assertThat(listed("rmc")).containsExactly("bfm-tv", "rmc-story", "rmc-decouverte", "rmc-life")
        rmcAuth.signOut()
        assertThat(listed("rmc")).containsExactly("bfm-tv")
    }

    @Test
    fun `the accounts are read once the handoff import is over`() = runBlocking<Unit> {
        m6.enqueue(200, "m6_live_logos.json")
        var listed: List<LiveChannel>? = null
        val listing = launch { listed = sources.single { it.groupId == "m6" }.liveChannels() }
        yield()
        assertThat(listed).isNull()

        m6Store.pair = someone
        ready.complete(Unit)
        listing.join()

        assertThat(listed).hasSize(4)
    }

    @Test
    fun `Parametres ties each account to its own Chaines`() {
        val tied = mutableListOf<Pair<ProviderAccount, Set<LiveChannelId>>>()

        val groups = ProviderGroups.of(tf1Auth, m6Auth, rmcAuth) { account, channels ->
            tied += account to channels
            account
        }

        assertThat(tied).containsExactly(tf1Auth to Tf1Live.ACCOUNT_IDS, m6Auth to M6Live.ACCOUNT_IDS, rmcAuth to RmcLive.ACCOUNT_IDS)
        assertThat(groups.last().channelIds).containsExactly("tv5mondeplus")
        assertThat(groups.associate { it.id to it.account })
            .containsExactly("tf1", tf1Auth, "francetv", null, "m6", m6Auth, "rmc", rmcAuth, "arte", null, "tv5monde", null)
    }

    @Test
    fun `a silent recovery of M6 plays with a new upfront token`() = runBlocking<Unit> {
        ready.complete(Unit)
        m6Store.pair = someone
        val catalog = catalog()
        val model = LivePlayerModel(LiveChannelId("m6"), scope, catalog::stream, { id, _ -> LiveChannel(id, "", 6, null, null) }) { 0L }
        suspend fun ready(after: Int) = withTimeout(10_000) {
            model.state.first { (it.flux as? LiveFlux.Ready)?.let { flux -> flux.request > after } == true }.flux as LiveFlux.Ready
        }
        repeat(2) { m6.enqueue(200, "m6_live_logos.json") }

        model.start()
        val first = ready(after = -1)
        // Playback failed: the licence refused, or out of the window after a pause.
        model.onError(first.request, behindWindow = true, at = LiveStart.Live, paused = false, cause = null)
        val second = ready(after = first.request)

        assertThat(listOf(first, second).map { it.stream.licenseHeaders.values.single() }).containsExactly("upfront-1", "upfront-2").inOrder()
        assertThat(m6Logins).isEqualTo(1)
    }

    @Test
    fun `a refused M6 password is sent once, whatever is opened, and never listed as an outage`() {
        ready.complete(Unit)
        m6Store.pair = someone
        refused = true
        val catalog = catalog()
        for (id in M6Live.ACCOUNT_IDS) {
            m6.enqueue(200, "m6_live_logos.json")
            val error = assertThrows(AccountException::class.java) { runBlocking { catalog.stream(id) } }
            assertThat(error.failure).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        }
        assertThat(m6Logins).isEqualTo(1)
        assertThat(listed("m6")).hasSize(4)
    }

    @Test
    fun `a refused RMC+ password is sent once, and BFM TV plays all the same`() {
        ready.complete(Unit)
        rmcStore.pair = someone
        rmcLogin.enqueueBody(400, """{"__type":"NotAuthorizedException","message":"Incorrect username or password."}""")
        val catalog = catalog()
        for (id in RmcLive.ACCOUNT_IDS) {
            val error = assertThrows(AccountException::class.java) { runBlocking { catalog.stream(id) } }
            assertThat(error.failure).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        }

        assertThat(runBlocking { catalog.stream(LiveChannelId("bfm-tv")) }.manifestUrl).contains("live-cdn-stream-euw1.bfmtv")
        assertThat(rmcLogin.requests).hasSize(1)
        assertThat(rmc.requests).isEmpty()
    }

    @Test
    fun `an M6 sign-in refused for an unknown reason is sent once and counts for one Chaine`() {
        ready.complete(Unit)
        m6Store.pair = someone
        refusedCode = 400006
        val health = InMemoryLocalHealthStore()
        val tracked = HealthTrackingLiveSource(sources.single { it.groupId == "m6" }, health) { 1 }

        repeat(2) {
            for (id in M6Live.ACCOUNT_IDS) {
                m6.enqueue(200, "m6_live_logos.json")
                val error = assertThrows(AccountException::class.java) { runBlocking { tracked.liveStream(id) } }
                assertThat(error.failure).isEqualTo(AccountFailure.REJECTED)
            }
        }

        assertThat(m6Logins).isEqualTo(1)
        assertThat(M6Live.ACCOUNT_IDS.filter { health.readLive(it).latest?.ok == false }).hasSize(1)
    }

    @Test
    fun `signed out, an account Chaine says it needs its account`() {
        ready.complete(Unit)
        val catalog = catalog()
        for (id in Tf1Live.ACCOUNT_IDS + M6Live.ACCOUNT_IDS + RmcLive.ACCOUNT_IDS) {
            val error = assertThrows(AccountException::class.java) { runBlocking { catalog.stream(id) } }
            assertThat(error.failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        }
        assertThat(ftv.requests + tf1.requests + m6.requests + rmc.requests + tf1Login.requests + rmcLogin.requests).isEmpty()
    }

    @Test
    fun `every Chaîne has its number, account or not`() {
        ready.complete(Unit)

        assertThat(sources.flatMap { it.directory }.associate { it.number to it.name }).containsExactly(
            1, "TF1", 2, "France 2", 3, "France 3", 4, "France 4", 5, "France 5", 6, "M6", 7, "Arte",
            8, "LCP-Public Sénat", 9, "W9", 10, "TMC", 11, "TFX", 12, "Gulli", 13, "BFM TV", 15, "LCI", 16, "franceinfo",
            19, "NOVO19", 20, "TF1 Séries Films", 21, "L'Équipe", 22, "6ter", 23, "RMC Story",
            24, "RMC Découverte", 25, "RMC Life", 26, "TV5MONDE", 27, "France 24",
        )
    }
}
