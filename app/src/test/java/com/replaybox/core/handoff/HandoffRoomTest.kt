package com.replaybox.core.handoff

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.RoomProfileDao
import com.replaybox.core.profile.Profiles
import com.replaybox.core.sync.LocalChanges
import com.replaybox.core.sync.RoomSyncStore
import com.replaybox.core.sync.SyncDocument
import com.replaybox.core.sync.SyncStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The handoff end to end on two real databases (Robolectric): com.replaybox's export read by the
 * new package's import, through the payload text as the pipe carries it.
 */
@RunWith(AndroidJUnit4::class)
class HandoffRoomTest {

    private val databases = ArrayList<ReplayboxDatabase>()

    @After
    fun close() = databases.forEach { it.close() }

    private fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
        .allowMainThreadQueries()
        .build()
        .also { databases += it }

    private val old = database()
    private val new = database()
    private val oldStore = RoomSyncStore(old, old.rawDao())
    private val newStore = RoomSyncStore(new, new.rawDao())

    private val oldDevice = FakeDeviceStore(HandoffDevice(currentProfileId = "zoe", maxHeight = 1080, m6DeviceId = "m6-device"))
    private val oldTf1 = FakeCredentials("a@example.com" to "pw-tf1")
    private val oldM6 = FakeCredentials("b@example.com" to "pw-m6")

    private val newDevice = FakeDeviceStore()
    private val newTf1 = FakeCredentials()
    private val newM6 = FakeCredentials()
    private val flags = FakeFlags()

    private suspend fun seedOld() {
        val profiles = RoomProfileDao(old, old.rawDao())
        val catalog = RoomCatalogDao(old, old.rawDao())
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 10, updatedAt = Profiles.PRISTINE_AT))
        profiles.putProfile(ProfileEntity("zoe", "Zoé", 3, createdAt = 20, updatedAt = 20))
        profiles.putProfile(ProfileEntity("léo", "Léo", 4, createdAt = 21, updatedAt = 21))
        profiles.deleteProfile("léo", at = 25)
        profiles.putSettings(ProfileSettingsEntity("zoe", false, "FRENCH", "XLARGE", "OPAQUE", "ORIGINAL", 30))
        catalog.putProgress(ProgressEntity("zoe", "e1", 754, 3600, updatedAt = 100, showId = "s1", showTitle = "Koh-Lanta"))
        catalog.putFavorite("zoe", "s1", at = 130)
        catalog.putFavorite("foyer", "s2", at = 140)
        catalog.removeFavorite("foyer", "s2", at = 150)
        catalog.putDismissal("foyer", "s3", "e9", at = 160)
    }

    /** The new package's first launch: its fresh install made a pristine « Foyer » of another colour. */
    private suspend fun seedNew() {
        RoomProfileDao(new, new.rawDao()).putProfile(ProfileEntity("foyer", "Foyer", 0, createdAt = 500, updatedAt = Profiles.PRISTINE_AT))
    }

    private fun peer() = FakePeer("").apply {
        beforeRead = {
            text = HandoffCodec.encode(HandoffExport(oldStore, oldDevice, mapOf("tf1" to oldTf1, "m6" to oldM6)).payload())
        }
    }

    private fun import(store: SyncStore = newStore) =
        HandoffImport(HandoffPackages.NEW, peer(), flags, store, newDevice, mapOf("tf1" to newTf1, "m6" to newM6), clock = { 1_000L })

    @Test
    fun `everything of com_replaybox comes over`() = runBlocking {
        seedOld()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        // Every Profile and row, the deleted Profile and the unpin trace included.
        assertThat(newStore.snapshot()).isEqualTo(oldStore.snapshot())
        assertThat(newDevice.restored).isEqualTo(oldDevice.device)
        assertThat(newTf1.value).isEqualTo(oldTf1.value)
        assertThat(newM6.value).isEqualTo(oldM6.value)
    }

    @Test
    fun `a pristine foyer made by the new install yields to the household's`() = runBlocking {
        seedOld()
        RoomProfileDao(old, old.rawDao()).putProfile(ProfileEntity("foyer", "Maison", 2, createdAt = 10, updatedAt = 40))
        seedNew()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        val foyer = newStore.snapshot().profiles.single { it.id == "foyer" }
        assertThat(foyer.name).isEqualTo("Maison")
        assertThat(newStore.snapshot()).isEqualTo(oldStore.snapshot())
    }

    @Test
    fun `two unedited foyers keep the household's colour`() = runBlocking {
        seedOld()
        RoomProfileDao(new, new.rawDao()).putProfile(ProfileEntity("foyer", "Foyer", 4, createdAt = 500, updatedAt = Profiles.PRISTINE_AT))

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(newStore.snapshot().profiles.single { it.id == "foyer" }.colorIndex).isEqualTo(2)
        assertThat(newStore.snapshot()).isEqualTo(oldStore.snapshot())
    }

    @Test
    fun `a household without foyer replaces the new install's`() = runBlocking {
        seedOld()
        RoomProfileDao(old, old.rawDao()).deleteProfile("foyer", at = 170)
        seedNew()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(newStore.snapshot()).isEqualTo(oldStore.snapshot())
    }

    @Test
    fun `a write that fails halfway leaves the database as it was`() = runBlocking {
        seedOld()
        seedNew()
        val before = newStore.snapshot()
        // The real apply, then a failure inside the same transaction: Room rolls every row back.
        val failing = object : SyncStore by newStore {
            override suspend fun apply(changes: LocalChanges): LocalChanges = new.withTransaction {
                newStore.apply(changes)
                throw IllegalStateException("disk full")
            }
        }

        assertThat(import(failing).run()).isEqualTo(HandoffOutcome.FAILED)

        assertThat(newStore.snapshot()).isEqualTo(before)
        assertThat(newStore.snapshot().isPristine()).isTrue()
        assertThat(newTf1.value).isNull()
        assertThat(newDevice.restored).isNull()
        assertThat(flags.importedAt()).isNull()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)
        assertThat(newStore.snapshot()).isEqualTo(oldStore.snapshot())
    }

    @Test
    fun `an empty com_replaybox still marks the import done`() = runBlocking {
        oldTf1.value = null
        oldM6.value = null
        oldDevice.device = HandoffDevice()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(newStore.snapshot()).isEqualTo(SyncDocument())
        assertThat(newTf1.value).isNull()
        assertThat(flags.importedAt()).isEqualTo(1_000L)
    }
}
