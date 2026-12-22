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
 * An Épisode is stored once, under one Saison: listing it under a second Programme takes it from
 * the first, whose cache must then stop counting as fresh. Same rules on Room and on the fake.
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
    fun `a Saison that loses an Épisode to another is read again`() = blocking<Unit> {
        for (dao in daos) {
            dao.putSeasons("lead", listOf(season("lead")), at = 100)
            dao.putEpisodes("lead:1", listOf(episode("e1", "lead:1"), episode("e2", "lead:1")), at = 100)
            dao.putSeasons("other", listOf(season("other")), at = 100)
            dao.putEpisodes("other:1", listOf(episode("e9", "other:1")), at = 100)

            dao.putSeasons("RC", listOf(season("RC")), at = 200)
            dao.putEpisodes("RC:1", listOf(episode("e1", "RC:1")), at = 200)

            assertThat(dao.programAt("lead:1")).isNull()
            assertThat(dao.programAt("lead")).isNull()
            assertThat(dao.programAt("RC:1")).isEqualTo(200)
            assertThat(dao.programAt("other:1")).isEqualTo(100)
            // Its own refresh takes nothing from anyone.
            dao.putEpisodes("RC:1", listOf(episode("e1", "RC:1")), at = 300)
            assertThat(dao.programAt("RC")).isEqualTo(200)
        }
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
