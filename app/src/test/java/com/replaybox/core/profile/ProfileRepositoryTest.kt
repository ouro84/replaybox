package com.replaybox.core.profile

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.blocking
import org.junit.Test
import kotlin.random.Random

class ProfileRepositoryTest {

    private var now = 1_000L
    private var ids = 0

    private fun repository(
        dao: FakeProfileDao = FakeProfileDao(),
        selection: FakeProfileSelection = FakeProfileSelection(),
    ) = ProfileRepository(dao, selection, clock = { now }, random = Random(7), newId = { "p${++ids}" })

    private fun FakeProfileDao.seed(id: String, createdAt: Long, deletedAt: Long? = null) =
        apply { rows[id] = ProfileEntity(id, id.uppercase(), 1, createdAt, createdAt, deletedAt) }

    @Test
    fun `the first load waits for beforeFirstLoad, so imported Profiles are read and no Foyer is made`() = blocking<Unit> {
        val dao = FakeProfileDao()
        val selection = FakeProfileSelection()
        // The local handoff import, run by beforeFirstLoad: the household's Profiles and current one.
        val profiles = ProfileRepository(dao, selection, clock = { now }, random = Random(7), newId = { "p${++ids}" }, beforeFirstLoad = {
            dao.seed("foyer", 5).seed("zoe", 6)
            dao.rows["foyer"] = dao.rows.getValue("foyer").copy(name = "Maison", updatedAt = 50)
            selection.select("zoe")
        })

        profiles.load()

        assertThat(dao.rows.getValue("foyer").name).isEqualTo("Maison")
        assertThat(dao.rows.getValue("foyer").updatedAt).isEqualTo(50L)
        assertThat(profiles.profiles.value.map { it.id }).containsExactly("foyer", "zoe")
        assertThat(profiles.currentProfile.value.id).isEqualTo("zoe")
    }

    @Test
    fun `an empty database gets the Foyer profile`() = blocking<Unit> {
        val dao = FakeProfileDao()
        val profiles = repository(dao)

        profiles.load()

        assertThat(profiles.currentProfile.value.id).isEqualTo(Profiles.FOYER_ID)
        assertThat(profiles.currentProfile.value.name).isEqualTo("Foyer")
        assertThat(profiles.profiles.value.map { it.id }).containsExactly(Profiles.FOYER_ID)
        val row = dao.rows.getValue(Profiles.FOYER_ID)
        assertThat(row.colorIndex).isIn(0 until Profiles.COLOR_COUNT)
        assertThat(row.createdAt).isEqualTo(1_000L)
        // Pristine: a fresh install never beats the household's Foyer, nor brings back a deleted one.
        assertThat(row.updatedAt).isEqualTo(Profiles.PRISTINE_AT)
        assertThat(row.deletedAt).isNull()
    }

    @Test
    fun `a Foyer recreated after a Sync deleted every profile beats the Foyer tombstone`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 5, deletedAt = 60).seed("anna", 7)
        val profiles = repository(dao, FakeProfileSelection("anna"))
        profiles.load()
        dao.rows["anna"] = dao.rows.getValue("anna").copy(updatedAt = 70, deletedAt = 70)
        now = 9_000L

        profiles.reload()

        val foyer = dao.rows.getValue(Profiles.FOYER_ID)
        assertThat(foyer.deletedAt).isNull()
        assertThat(foyer.createdAt).isEqualTo(5L) // the tombstone's: never taken for a pristine Foyer
        assertThat(foyer.updatedAt).isEqualTo(9_000L)
        assertThat(profiles.currentProfile.value.id).isEqualTo(Profiles.FOYER_ID)
    }

    @Test
    fun `new profiles take the colours no live profile wears, so five profiles all differ`() = blocking<Unit> {
        repeat(10) { seed ->
            val dao = FakeProfileDao()
            var n = 0
            val profiles = ProfileRepository(dao, FakeProfileSelection(), clock = { now }, random = Random(seed), newId = { "p${++n}" })
            repeat(4) { assertThat(profiles.create("P$it")).isInstanceOf(ProfileResult.Done::class.java) }

            assertThat(profiles.profiles.value.map { it.colorIndex }.toSet()).containsExactly(0, 1, 2, 3, 4)
        }
    }

    @Test
    fun `a new profile takes the only free colour, a given colour is kept`() = blocking<Unit> {
        val dao = FakeProfileDao()
        listOf("a", "b", "c").forEachIndexed { i, id -> dao.rows[id] = ProfileEntity(id, id.uppercase(), i + 5, 0, 0) }
        val profiles = repository(dao)

        val given = (profiles.create("Given", colorIndex = 1) as ProfileResult.Done).profile
        val made = (profiles.create("New") as ProfileResult.Done).profile

        assertThat(given.colorIndex).isEqualTo(1)
        // Stored 5, 6, 7 read as 0, 1, 2 (a Sync may bring any index); 1 again for Given: 3 and 4 are free.
        assertThat(made.colorIndex).isIn(listOf(3, 4))
    }

    @Test
    fun `once every colour is taken any colour goes`() {
        repeat(20) { seed ->
            assertThat(Profiles.newColor(listOf(0, 1, 2, 3, 4), Random(seed))).isIn(0 until Profiles.COLOR_COUNT)
            assertThat(Profiles.newColor(listOf(0, 1, 3, 4), Random(seed))).isEqualTo(2)
        }
    }

    @Test
    fun `the current profile is the one this device remembers`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1).seed("anna", 2)
        val profiles = repository(dao, FakeProfileSelection("anna"))

        assertThat(profiles.currentId()).isEqualTo("anna")
    }

    @Test
    fun `a forgotten or deleted profile falls back to Foyer, then to the oldest live one`() = blocking<Unit> {
        val withFoyer = repository(FakeProfileDao().seed("anna", 1).seed("foyer", 2), FakeProfileSelection("gone"))
        assertThat(withFoyer.currentId()).isEqualTo("foyer")

        val withoutFoyer = FakeProfileDao().seed("foyer", 1, deletedAt = 5).seed("zoe", 3).seed("anna", 2)
        assertThat(repository(withoutFoyer, FakeProfileSelection(null)).currentId()).isEqualTo("anna")
    }

    @Test
    fun `profiles are listed oldest first, tombstones left out`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("zoe", 3).seed("foyer", 1).seed("old", 2, deletedAt = 9)
        val profiles = repository(dao)
        profiles.load()

        assertThat(profiles.profiles.value.map { it.id }).containsExactly("foyer", "zoe").inOrder()
    }

    @Test
    fun `create stores a trimmed name and a random colour`() = blocking<Unit> {
        val dao = FakeProfileDao()
        val profiles = repository(dao)
        now = 2_000L

        val result = profiles.create("  Anna  ")

        val created = (result as ProfileResult.Done).profile
        assertThat(created.name).isEqualTo("Anna")
        assertThat(created.colorIndex).isIn(0 until Profiles.COLOR_COUNT)
        assertThat(dao.rows.getValue(created.id).createdAt).isEqualTo(2_000L)
        assertThat(profiles.profiles.value.map { it.name }).containsExactly("Foyer", "Anna").inOrder()
        // Creating does not switch.
        assertThat(profiles.currentProfile.value.id).isEqualTo(Profiles.FOYER_ID)
    }

    @Test
    fun `names are 1 to 20 characters once trimmed`() = blocking<Unit> {
        val profiles = repository()

        assertThat(profiles.create("   ")).isEqualTo(ProfileResult.InvalidName)
        assertThat(profiles.create("a".repeat(21))).isEqualTo(ProfileResult.InvalidName)
        assertThat(profiles.create(" " + "é".repeat(20) + " ")).isInstanceOf(ProfileResult.Done::class.java)
        assertThat(profiles.profiles.value).hasSize(2)
    }

    @Test
    fun `a name another live profile has is refused, case and accents ignored`() = blocking<Unit> {
        val profiles = repository()
        profiles.create("Zoé")

        assertThat(profiles.create(" zoe ")).isEqualTo(ProfileResult.NameTaken)
        assertThat(profiles.create("FOYER")).isEqualTo(ProfileResult.NameTaken)
        assertThat(profiles.profiles.value.map { it.name }).containsExactly("Foyer", "Zoé").inOrder()
    }

    @Test
    fun `create keeps the colour the name entry previewed`() = blocking<Unit> {
        val profiles = repository()

        val anna = (profiles.create("Anna", colorIndex = 3) as ProfileResult.Done).profile
        val zoe = (profiles.create("Zoé", colorIndex = 8) as ProfileResult.Done).profile

        assertThat(anna.colorIndex).isEqualTo(3)
        assertThat(zoe.colorIndex).isEqualTo(3)
    }

    @Test
    fun `a deleted profile's name is free again`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1).seed("anna", 2, deletedAt = 3)

        assertThat(repository(dao).create("Anna")).isInstanceOf(ProfileResult.Done::class.java)
    }

    @Test
    fun `rename refuses another profile's name but keeps its own in a new case`() = blocking<Unit> {
        val profiles = repository()
        val anna = (profiles.create("Anna") as ProfileResult.Done).profile

        assertThat(profiles.rename(anna.id, "foyer")).isEqualTo(ProfileResult.NameTaken)
        assertThat(profiles.rename(anna.id, "ANNA")).isInstanceOf(ProfileResult.Done::class.java)
        assertThat(profiles.profiles.value.map { it.name }).containsExactly("Foyer", "ANNA").inOrder()
    }

    @Test
    fun `an unchanged rename writes nothing, even for a Sync duplicate`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1)
        dao.rows["a"] = ProfileEntity("a", "Zoé", 1, 2, 2, null)
        dao.rows["b"] = ProfileEntity("b", "zoe", 2, 3, 3, null)
        val profiles = repository(dao)
        now = 9_000L

        assertThat(profiles.rename("a", " Zoé ")).isInstanceOf(ProfileResult.Done::class.java)
        assertThat(dao.rows.getValue("a").updatedAt).isEqualTo(2L)
        // Its case or accents only: allowed although the duplicate reads the same.
        assertThat(profiles.rename("a", "ZOÉ")).isInstanceOf(ProfileResult.Done::class.java)
        assertThat(dao.rows.getValue("a").updatedAt).isEqualTo(9_000L)
        assertThat(profiles.rename("a", "Foyer")).isEqualTo(ProfileResult.NameTaken)
    }

    @Test
    fun `inner runs of spaces collapse, and count for the name taken`() = blocking<Unit> {
        val profiles = repository()
        val zoe = (profiles.create("Zoé  Martin") as ProfileResult.Done).profile

        assertThat(zoe.name).isEqualTo("Zoé Martin")
        assertThat(profiles.create("zoe martin")).isEqualTo(ProfileResult.NameTaken)
        assertThat(profiles.create("Zoé \t Martin")).isEqualTo(ProfileResult.NameTaken)
        assertThat(ProfileRepository.validName("  ")).isNull()
    }

    @Test
    fun `the limit is checked before the name`() = blocking<Unit> {
        val dao = FakeProfileDao()
        (1..5).forEach { dao.seed("p$it", it.toLong()) }

        assertThat(repository(dao).create("P1")).isEqualTo(ProfileResult.LimitReached)
    }

    @Test
    fun `a sixth live profile is refused, tombstones do not count`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1).seed("gone", 2, deletedAt = 3)
        val profiles = repository(dao)
        repeat(4) { assertThat(profiles.create("P$it")).isInstanceOf(ProfileResult.Done::class.java) }

        assertThat(profiles.create("Sixth")).isEqualTo(ProfileResult.LimitReached)
        assertThat(profiles.profiles.value).hasSize(5)
    }

    @Test
    fun `more than five profiles after a merge are kept, creation refused`() = blocking<Unit> {
        val dao = FakeProfileDao()
        (1..6).forEach { dao.seed("p$it", it.toLong()) }
        val profiles = repository(dao)

        assertThat(profiles.create("Seventh")).isEqualTo(ProfileResult.LimitReached)
        assertThat(profiles.profiles.value).hasSize(6)
    }

    @Test
    fun `rename trims, dates the change and updates the current profile`() = blocking<Unit> {
        val dao = FakeProfileDao()
        val profiles = repository(dao)
        profiles.load()
        now = 3_000L

        val result = profiles.rename(Profiles.FOYER_ID, " Maison ")

        assertThat((result as ProfileResult.Done).profile.name).isEqualTo("Maison")
        assertThat(dao.rows.getValue(Profiles.FOYER_ID).updatedAt).isEqualTo(3_000L)
        assertThat(profiles.currentProfile.value.name).isEqualTo("Maison")
        assertThat(profiles.rename(Profiles.FOYER_ID, "")).isEqualTo(ProfileResult.InvalidName)
        assertThat(profiles.rename("nobody", "Anna")).isEqualTo(ProfileResult.Unknown)
    }

    @Test
    fun `switching persists the choice on this device`() = blocking<Unit> {
        val selection = FakeProfileSelection()
        val profiles = repository(FakeProfileDao().seed("foyer", 1).seed("anna", 2), selection)

        assertThat(profiles.switchTo("anna")).isInstanceOf(ProfileResult.Done::class.java)

        assertThat(profiles.currentProfile.value.id).isEqualTo("anna")
        assertThat(selection.id).isEqualTo("anna")
        assertThat(profiles.switchTo("nobody")).isEqualTo(ProfileResult.Unknown)
        assertThat(profiles.currentProfile.value.id).isEqualTo("anna")
    }

    @Test
    fun `deleting leaves a dated tombstone and removes the profile's rows`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1).seed("anna", 2)
        val profiles = repository(dao)
        now = 4_000L

        assertThat(profiles.delete("anna")).isInstanceOf(ProfileResult.Done::class.java)

        val tombstone = dao.rows.getValue("anna")
        assertThat(tombstone.deletedAt).isEqualTo(4_000L)
        assertThat(tombstone.updatedAt).isEqualTo(4_000L)
        assertThat(dao.deletedRowsOf).containsExactly("anna")
        assertThat(profiles.profiles.value.map { it.id }).containsExactly("foyer")
        assertThat(profiles.delete("anna")).isEqualTo(ProfileResult.Unknown)
    }

    @Test
    fun `deleting the current profile remembers the new one even when none was stored`() = blocking<Unit> {
        val selection = FakeProfileSelection(null)
        val profiles = repository(FakeProfileDao().seed("foyer", 1).seed("anna", 2), selection)
        assertThat(profiles.currentId()).isEqualTo("foyer")

        profiles.delete("foyer")

        assertThat(profiles.currentProfile.value.id).isEqualTo("anna")
        assertThat(selection.id).isEqualTo("anna")
    }

    @Test
    fun `only live profiles are live`() = blocking<Unit> {
        val profiles = repository(FakeProfileDao().seed("foyer", 1).seed("gone", 2, deletedAt = 3))

        assertThat(profiles.isLive("foyer")).isTrue()
        assertThat(profiles.isLive("gone")).isFalse()
        assertThat(profiles.isLive("nobody")).isFalse()
    }

    @Test
    fun `the last live profile cannot be deleted`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1, deletedAt = 2).seed("anna", 3)
        val profiles = repository(dao)

        assertThat(profiles.delete("anna")).isEqualTo(ProfileResult.LastProfile)
        assertThat(dao.rows.getValue("anna").deletedAt).isNull()
    }

    @Test
    fun `deleting the current profile switches to another one`() = blocking<Unit> {
        val selection = FakeProfileSelection("anna")
        val profiles = repository(FakeProfileDao().seed("zoe", 1).seed("foyer", 2).seed("anna", 3), selection)
        assertThat(profiles.currentId()).isEqualTo("anna")

        profiles.delete("anna")

        assertThat(profiles.currentProfile.value.id).isEqualTo("foyer")
        assertThat(selection.id).isEqualTo("foyer")
    }

    @Test
    fun `a sync reload shows a profile renamed elsewhere`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("foyer", 1).seed("anna", 2)
        val profiles = repository(dao, FakeProfileSelection("anna"))
        profiles.load()
        dao.rows["anna"] = dao.rows.getValue("anna").copy(name = "Annabelle", updatedAt = 50)

        profiles.reload()

        assertThat(profiles.currentProfile.value.name).isEqualTo("Annabelle")
        assertThat(profiles.profiles.value.map { it.name }).containsExactly("FOYER", "Annabelle").inOrder()
    }

    @Test
    fun `a sync reload after the current profile was deleted elsewhere switches like a local delete`() = blocking<Unit> {
        val dao = FakeProfileDao().seed("zoe", 1).seed("foyer", 2).seed("anna", 3)
        val selection = FakeProfileSelection("anna")
        val profiles = repository(dao, selection)
        profiles.load()
        dao.rows["anna"] = dao.rows.getValue("anna").copy(updatedAt = 60, deletedAt = 60)

        profiles.reload()

        assertThat(profiles.currentProfile.value.id).isEqualTo("foyer")
        assertThat(selection.id).isEqualTo("foyer")
        assertThat(profiles.isLive("anna")).isFalse()
        assertThat(dao.rows.getValue("anna").deletedAt).isEqualTo(60) // the Sync's own date, not this clock
    }

    @Test
    fun `a sync reload remembers nothing on a device that never chose`() = blocking<Unit> {
        val selection = FakeProfileSelection(null)
        val profiles = repository(FakeProfileDao().seed("foyer", 1), selection)

        profiles.reload()

        assertThat(profiles.currentProfile.value.id).isEqualTo("foyer")
        assertThat(selection.id).isNull()
    }
}

/** In-memory ProfileDao mirroring RoomProfileDao. */
class FakeProfileDao : ProfileDao {
    val rows = LinkedHashMap<String, ProfileEntity>()
    val settingsRows = HashMap<String, ProfileSettingsEntity>()

    /** Profiles whose Progress, pins, dismissals and settings were removed. */
    val deletedRowsOf = ArrayList<String>()

    override suspend fun profiles(): List<ProfileEntity> = rows.values.toList()

    override suspend fun putProfile(profile: ProfileEntity) {
        rows[profile.id] = profile
    }

    override suspend fun deleteProfile(id: String, at: Long) {
        rows[id]?.let { rows[id] = it.copy(updatedAt = at, deletedAt = at) }
        settingsRows.remove(id)
        regionRows.remove(id)
        deletedRowsOf += id
    }

    /** Runs before each settings read (tests hold a load back with it). */
    var beforeSettingsRead: suspend (profileId: String) -> Unit = {}

    override suspend fun settings(profileId: String): ProfileSettingsEntity? {
        beforeSettingsRead(profileId)
        return settingsRows[profileId]
    }

    override suspend fun putSettings(settings: ProfileSettingsEntity) {
        settingsRows[settings.profileId] = settings
    }

    val regionRows = HashMap<String, ProfileRegionEntity>()

    /** Runs before each region read. */
    var beforeRegionRead: suspend (profileId: String) -> Unit = {}

    override suspend fun region(profileId: String): ProfileRegionEntity? {
        beforeRegionRead(profileId)
        return regionRows[profileId]
    }

    override suspend fun putRegion(row: ProfileRegionEntity) {
        regionRows[row.profileId] = row
    }
}

class FakeProfileSelection(var id: String? = null) : ProfileSelection {
    override fun currentId(): String? = id
    override fun select(id: String) {
        this.id = id
    }
}
