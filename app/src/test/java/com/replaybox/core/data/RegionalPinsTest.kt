package com.replaybox.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.profile.Profiles
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A pinned Programme of a region stays in Favoris whatever region the Profile has now (SPEC « Ma
 * région »). On Room too: a Programme has one row there, under one Chaîne.
 */
@RunWith(AndroidJUnit4::class)
class RegionalPinsTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    @After
    fun close() = db.close()

    private val daos: List<CatalogDao> = listOf(RoomCatalogDao(db, db.rawDao()), FakeCatalogDao())
    private val national = listOf("france-2", "france-3")
    private val pages = setOf("france-3_bretagne", "france-3_grand-est")

    private fun chaine(id: String, vararg shows: Show, page: Show? = null) = FakeProvider(
        channel = Channel(id, id), showsResult = shows.toList(), keepsUnlistedPins = true, showResult = page,
        homes = mapOf("littoral" to "france-3_bretagne"),
    )

    private suspend fun CatalogStore.pins() = favoriteChannelShows(national + pages).map { it.show.title to it.channelId }

    @Test
    fun `the pin of a region left for another stays, and nothing is asked again`() = blocking<Unit> {
        for (dao in daos) {
            val catalog = CatalogStore(dao) { 1_000L }
            val france2 = chaine("france-2", show("a", "A"), page = show("littoral", "Littoral"))
            catalog.refreshListings(listOf(france2, chaine("france-3_bretagne", show("littoral", "Littoral"))))
            catalog.toggleFavorite(ShowId("littoral"))
            catalog.refreshListings(listOf(chaine("france-3_grand-est", show("rund-um", "Rund Um"))))

            repeat(2) { catalog.refreshPinned(national + "france-3_grand-est", { france2 }, unlisted = pages) }

            assertThat(catalog.pins()).containsExactly("Littoral" to "france-3_bretagne")
            assertThat(france2.showCalls).isEqualTo(0)
        }
    }

    @Test
    fun `the pin of a region never chosen here is read once, and stays when it is chosen`() = blocking<Unit> {
        for (dao in daos) {
            val catalog = CatalogStore(dao) { 1_000L }
            dao.putFavorite(Profiles.FOYER_ID, "littoral", 1_000L)
            val france2 = chaine("france-2", show("a", "A"), page = show("littoral", "Littoral"))
            catalog.refreshListings(listOf(france2))

            repeat(2) { catalog.refreshPinned(national, { france2 }, unlisted = pages) }

            assertThat(catalog.pins()).containsExactly("Littoral" to "france-3_bretagne")
            assertThat(france2.showCalls).isEqualTo(1)

            catalog.refreshListings(listOf(chaine("france-3_bretagne", show("b", "Bali Breizh"))))
            assertThat(catalog.pins()).containsExactly("Littoral" to "france-3_bretagne")
        }
    }
}
