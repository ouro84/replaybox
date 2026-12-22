package com.replaybox.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.CachedProvider
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An Épisode has one row, but every Saison listing it shows it, in its own order, and none has to
 * be read again because another one was. Same rules on Room and on the fake.
 */
@RunWith(AndroidJUnit4::class)
class SharedEpisodesTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    @After
    fun close() = db.close()

    private val daos: List<CatalogDao> = listOf(RoomCatalogDao(db, db.rawDao()), FakeCatalogDao())

    private fun season(show: String) = Season(SeasonId("$show:1"), ShowId(show), 1, "Saison 1")

    @Test
    fun `two Saisons share Épisodes, each in its own order, and neither is read again`() = blocking<Unit> {
        for (dao in daos) {
            dao.put("lead", "e1", "e2", "e3")
            dao.put("RC", "e3", "e0", "e2")
            // Refreshed in turn, as two pinned Programmes are.
            repeat(3) {
                assertThat(dao.ids("lead")).containsExactly("e1", "e2", "e3").inOrder()
                assertThat(dao.ids("RC")).containsExactly("e3", "e0", "e2").inOrder()
                assertThat(dao.episodes("lead:1").map { it.seasonId?.value }.distinct()).containsExactly("lead:1")
                assertThat(dao.programAt("lead:1")).isNotNull()
                assertThat(dao.programAt("lead")).isNotNull()
                assertThat(dao.programAt("RC:1")).isNotNull()
                if (it % 2 == 0) dao.put("lead", "e1", "e2", "e3") else dao.put("RC", "e3", "e0", "e2")
            }
        }
    }

    @Test
    fun `a Saison dropping a shared Épisode leaves it to the other`() = blocking<Unit> {
        for (dao in daos) {
            dao.put("lead", "e1", "e2")
            dao.put("RC", "e2", "e3")
            dao.put("RC", "e3")
            assertThat(dao.ids("lead")).containsExactly("e1", "e2").inOrder()
            assertThat(dao.ids("RC")).containsExactly("e3")
            dao.put("lead", "e1")
            assertThat(dao.ids("lead")).containsExactly("e1")
            assertThat(dao.episodesById(listOf("e2"))).isEmpty()
        }
    }

    private suspend fun CatalogDao.put(show: String, vararg ids: String) {
        putSeasons(show, listOf(season(show)), at = 100)
        putEpisodes("$show:1", ids.map { episode(it, "$show:1") }, at = 100)
    }

    private suspend fun CatalogDao.ids(show: String) = episodes("$show:1").map { it.id.value }

    @Test
    fun `a shared Épisode keeps the number each Programme gives it`() = blocking<Unit> {
        for (dao in daos) {
            val catalog = CatalogStore(dao) { 1_000L }
            fun programme(show: String, vararg numbers: Pair<String, Int?>) = CachedProvider(
                FakeProvider(
                    seasonsResult = listOf(season(show)),
                    episodesResult = numbers.map { (id, number) -> episode(id, "$show:1").copy(number = number) },
                ),
                catalog,
            )
            val series = programme("lead", "e1" to 1, "e2" to 2, "e3" to 3)
            val collection = programme("RC", "e2" to null, "e9" to 1)
            suspend fun numbers(provider: CachedProvider, show: String) =
                provider.episodes(provider.seasons(ShowId(show)).single().id).map { it.id.value to it.number }

            repeat(2) {
                assertThat(numbers(series, "lead")).containsExactly("e1" to 1, "e2" to 2, "e3" to 3).inOrder()
                assertThat(numbers(collection, "RC")).containsExactly("e9" to 1, "e2" to null).inOrder()
            }
            assertThat(catalog.nextEpisode(series, ShowId("lead"), EpisodeId("e1"))?.episode?.id).isEqualTo(EpisodeId("e2"))

            // Dropped by the collection, then listed again: the series never changes.
            for (listed in listOf(listOf("e9"), listOf("e2", "e9"))) {
                dao.putEpisodes("RC:1", listed.map { episode(it, "RC:1") }, at = 1_000)
                assertThat(numbers(series, "lead")).containsExactly("e1" to 1, "e2" to 2, "e3" to 3).inOrder()
            }
        }
    }

    @Test
    fun `a Saison that disappears leaves no mark behind`() = blocking<Unit> {
        val dao = daos.first()
        suspend fun marks() = db.rawDao().marks("shared:", "shared;").map { it.key.removePrefix("shared:") }
        dao.put("lead", "e1", "e2")
        dao.put("RC", "e2")
        assertThat(marks()).containsExactly("lead:1\ne2")

        dao.moveShow("lead", "RC", at = 200)
        assertThat(marks()).isEmpty()
        // Read again if anybody still opens it, rather than shown with rows missing.
        assertThat(dao.programAt("lead")).isNull()
        assertThat(dao.programAt("lead:1")).isNull()
        // Its last rows come back to nobody.
        dao.put("other", "e1")
        assertThat(marks()).isEmpty()

        dao.put("RC2", "e1")
        assertThat(marks()).containsExactly("other:1\ne1")
        dao.putSeasons("other", listOf(Season(SeasonId("other:2"), ShowId("other"), 2, "Saison 2")), at = 300)
        assertThat(marks()).isEmpty()
        assertThat(dao.ids("RC2")).containsExactly("e1")
    }

    @Test
    fun `going back to the first Programme shows its Épisodes`() = blocking<Unit> {
        for (dao in daos) {
            val catalog = CatalogStore(dao) { 1_000L }
            fun programme(show: String) = CachedProvider(
                FakeProvider(seasonsResult = listOf(season(show)), episodesResult = listOf(episode("e1", "$show:1"))),
                catalog,
            )
            val lead = programme("lead")
            val collection = programme("RC")
            suspend fun open(provider: CachedProvider, show: String) = provider.episodes(provider.seasons(ShowId(show)).single().id)

            assertThat(open(lead, "lead").map { it.id }).containsExactly(EpisodeId("e1"))
            assertThat(open(collection, "RC").map { it.id }).containsExactly(EpisodeId("e1"))
            assertThat(open(lead, "lead").map { it.id }).containsExactly(EpisodeId("e1"))
        }
    }
}
