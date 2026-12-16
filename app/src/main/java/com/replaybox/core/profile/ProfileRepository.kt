package com.replaybox.core.profile

import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.model.Titles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.random.Random

/** Outcome of a change to the Profiles; each refusal names its rule so the UI can word it. */
sealed interface ProfileResult {
    data class Done(val profile: Profile) : ProfileResult

    /** Empty or longer than [Profiles.NAME_MAX_LENGTH] characters once trimmed. */
    object InvalidName : ProfileResult

    /**
     * Another live Profile already has this name, case and accents ignored ([Titles.normalize]).
     * Only this device's own changes are checked: a Sync merge may still bring a duplicate.
     */
    object NameTaken : ProfileResult

    /** Already [Profiles.MAX_LIVE] live Profiles (or more, after a Sync merge). */
    object LimitReached : ProfileResult

    /** The last live Profile is never deleted. */
    object LastProfile : ProfileResult

    /** No live Profile has this id. */
    object Unknown : ProfileResult
}

/**
 * The household's Profiles (ROADMAP « Profils »): the live list, the current Profile of this
 * device, and the rules to create (at most [Profiles.MAX_LIVE] live ones), rename, delete
 * (never the last; a tombstone stays for the Sync) and switch.
 *
 * [currentProfile] and [profiles] start from a « Foyer » placeholder and fill on the first
 * [load] (every operation loads first); a database with no live Profile (fresh install) gets
 * « Foyer ». The current Profile is remembered per device by [selection], never synced, and
 * falls back to « Foyer », then to the oldest live Profile.
 */
class ProfileRepository(
    private val dao: ProfileDao,
    private val selection: ProfileSelection,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /**
     * Awaited before the first read: the local handoff (SPEC « Transfert local ») brings the
     * household over before a fresh install's « Foyer » is made or the current Profile is picked.
     */
    private val beforeFirstLoad: suspend () -> Unit = {},
) {
    private val mutex = Mutex()
    private var loaded = false

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    private val _current = MutableStateFlow(
        Profile(selection.currentId() ?: Profiles.FOYER_ID, Profiles.DEFAULT_NAME, colorIndex = 0),
    )

    /** Live Profiles, oldest first. */
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    /** The Profile whose data the app shows on this device. */
    val currentProfile: StateFlow<Profile> = _current.asStateFlow()

    /** Reads the Profiles once (idempotent); creates « Foyer » when none is live. */
    suspend fun load() {
        mutex.withLock { ensureLoaded() }
    }

    /**
     * Reads the Profiles again after a Sync wrote them: a rename made elsewhere shows, and a
     * Profile deleted elsewhere leaves the list. When it was this device's current Profile, the
     * device falls back as after a local delete (« Foyer », else the oldest) and remembers it.
     * No live Profile left gets « Foyer », as on a fresh install.
     */
    suspend fun reload() {
        mutex.withLock {
            refresh()
            loaded = true
            val stored = selection.currentId()
            if (stored != null && stored != _current.value.id) selection.select(_current.value.id)
        }
    }

    /** The current Profile's id, after the first [load]. */
    suspend fun currentId(): String {
        load()
        return _current.value.id
    }

    /** Whether [id] is a live Profile (not deleted, not unknown): a late write for another one is dropped. */
    suspend fun isLive(id: String): Boolean {
        load()
        return _profiles.value.any { it.id == id }
    }

    /**
     * Creates a Profile named [name] with avatar colour [colorIndex]; by default a colour no live
     * Profile wears ([Profiles.newColor]); the name entry passes the one its preview already
     * shows. It does not become the current one.
     */
    suspend fun create(name: String, colorIndex: Int? = null): ProfileResult = mutex.withLock {
        ensureLoaded()
        val clean = validName(name) ?: return@withLock ProfileResult.InvalidName
        if (_profiles.value.size >= Profiles.MAX_LIVE) return@withLock ProfileResult.LimitReached
        if (nameTaken(clean, exceptId = null)) return@withLock ProfileResult.NameTaken
        val now = clock()
        val color = colorIndex ?: Profiles.newColor(_profiles.value.map { it.colorIndex }, random)
        val entity = ProfileEntity(newId(), clean, Math.floorMod(color, Profiles.COLOR_COUNT), now, now)
        dao.putProfile(entity)
        refresh()
        ProfileResult.Done(entity.toProfile())
    }

    suspend fun rename(id: String, name: String): ProfileResult = mutex.withLock {
        ensureLoaded()
        val clean = validName(name) ?: return@withLock ProfileResult.InvalidName
        val entity = liveEntity(id) ?: return@withLock ProfileResult.Unknown
        // The same name again: nothing to write (no Sync noise), even for a Sync duplicate.
        if (clean == entity.name) return@withLock ProfileResult.Done(entity.toProfile())
        // Only its case or accents change: no other Profile can be in the way it was not already in.
        val sameName = sameName(clean, entity.name)
        if (!sameName && nameTaken(clean, exceptId = id)) return@withLock ProfileResult.NameTaken
        val renamed = entity.copy(name = clean, updatedAt = clock())
        dao.putProfile(renamed)
        refresh()
        ProfileResult.Done(renamed.toProfile())
    }

    /**
     * Deletes Profile [id]: a dated tombstone stays (the Sync deletes it elsewhere), its rows
     * leave this device. Deleting the current Profile switches to « Foyer », else the oldest.
     */
    suspend fun delete(id: String): ProfileResult = mutex.withLock {
        ensureLoaded()
        val entity = liveEntity(id) ?: return@withLock ProfileResult.Unknown
        if (_profiles.value.size <= 1) return@withLock ProfileResult.LastProfile
        dao.deleteProfile(id, clock())
        refresh()
        // Remember the Profile shown now, even when none was stored before (the fallback).
        selection.select(_current.value.id)
        ProfileResult.Done(entity.toProfile())
    }

    /** Makes [id] the current Profile of this device. */
    suspend fun switchTo(id: String): ProfileResult = mutex.withLock {
        ensureLoaded()
        val profile = _profiles.value.firstOrNull { it.id == id } ?: return@withLock ProfileResult.Unknown
        selection.select(id)
        _current.value = profile
        ProfileResult.Done(profile)
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        beforeFirstLoad()
        refresh()
        loaded = true
    }

    /** True when a live Profile other than [exceptId] is named [name], case and accents ignored. */
    private fun nameTaken(name: String, exceptId: String?): Boolean =
        _profiles.value.any { it.id != exceptId && sameName(it.name, name) }

    private suspend fun liveEntity(id: String): ProfileEntity? =
        dao.profiles().firstOrNull { it.id == id && it.deletedAt == null }

    private suspend fun refresh() {
        var live = liveEntities()
        if (live.isEmpty()) {
            dao.putProfile(newFoyer())
            live = liveEntities()
        }
        val list = live.map { it.toProfile() }
        _profiles.value = list
        val stored = selection.currentId()
        _current.value = list.firstOrNull { it.id == stored }
            ?: list.firstOrNull { it.id == Profiles.FOYER_ID }
            ?: list.first()
    }

    /**
     * « Foyer » for a device with no live Profile. A fresh install's is pristine
     * ([Profiles.PRISTINE_AT]): it never beats the household's Foyer, nor brings back one the
     * household deleted. After a Sync deleted every Profile, the Foyer tombstone is here: the new
     * Foyer is a real edit dated now, so it wins over the tombstone, and it keeps the tombstone's
     * creation date, so `updatedAt != createdAt` and the Sync never takes it for an unedited
     * migration Foyer (RoomSyncStore).
     */
    private suspend fun newFoyer(): ProfileEntity {
        val color = random.nextInt(Profiles.COLOR_COUNT)
        val tombstone = dao.profiles().firstOrNull { it.id == Profiles.FOYER_ID }
        if (tombstone != null) {
            return ProfileEntity(Profiles.FOYER_ID, Profiles.DEFAULT_NAME, color, tombstone.createdAt, clock())
        }
        return ProfileEntity(Profiles.FOYER_ID, Profiles.DEFAULT_NAME, color, clock(), Profiles.PRISTINE_AT)
    }

    private suspend fun liveEntities(): List<ProfileEntity> =
        dao.profiles().filter { it.deletedAt == null }.sortedWith(compareBy({ it.createdAt }, { it.id }))

    companion object {
        /** Case, accents and runs of spaces ignored: two names that read the same. */
        fun sameName(a: String, b: String): Boolean =
            Titles.normalize(a).replace(WHITESPACE, " ") == Titles.normalize(b).replace(WHITESPACE, " ")

        private val WHITESPACE = Regex("\\s+")

        /** [name] trimmed when it has 1 to [Profiles.NAME_MAX_LENGTH] characters, else null. */
        fun validName(name: String): String? {
            // Inner runs of spaces collapse: « Zoé  Martin » is « Zoé Martin », as on the box keyboard.
            val trimmed = name.trim().replace(WHITESPACE, " ")
            return trimmed.takeIf { it.codePointCount(0, it.length) in 1..Profiles.NAME_MAX_LENGTH }
        }
    }
}

private fun ProfileEntity.toProfile() = Profile(id, name, colorIndex, createdAt)
