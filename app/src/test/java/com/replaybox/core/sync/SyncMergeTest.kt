package com.replaybox.core.sync

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.UpNextDismissalEntity
import org.junit.Test

/**
 * The merge on realistic documents (`src/test/resources/sync/`): a box and a phone of the same
 * household, each with its own edits. Every scenario is merged in both orders: the household
 * converges whichever device syncs first.
 */
class SyncMergeTest {

    @Test
    fun `the same rows edited on two devices keep the latest edit, in both orders`() {
        val merged = mergedBothWays("conflict")
        val foyer = merged.profile("foyer")

        assertThat(foyer.progress("tf1:koh-lanta-s24e3").positionSeconds).isEqualTo(1834) // box, later
        assertThat(foyer.progress("ftv:cesar-wagner-s3e2").positionSeconds).isEqualTo(2400) // phone, later
        assertThat(foyer.favorites.single().addedAt).isEqualTo(1796950000000) // phone pinned again later
        assertThat(foyer.settings).isEqualTo(SyncSettings(false, "FRENCH", "XLARGE", "OPAQUE", "ORIGINAL", 1797200000000))
        assertThat(foyer.colorIndex).isEqualTo(4) // the phone's Profile row is the later one
    }

    @Test
    fun `the box applies the phone's later rows, with their own dates`() {
        val result = merge("conflict/box.json", "conflict/phone.json")

        assertThat(result.changes.progress.map { it.after }).containsExactly(
            ProgressEntity(
                "foyer", "ftv:cesar-wagner-s3e2", 2400, 5400, 1797150000000, "ftv:cesar-wagner", "César Wagner",
                "Le Fantôme de Strasbourg", "https://www.france.tv/image/cesar-wagner-s3e2.jpg",
            ),
        )
        assertThat(result.changes.progress.single().before?.positionSeconds).isEqualTo(600)
        assertThat(result.changes.settings.single().after?.updatedAt).isEqualTo(1797200000000)
        assertThat(result.changes.profiles.single().after)
            .isEqualTo(ProfileEntity("foyer", "Foyer", 4, 1791000000000, 1791000000000))
        assertThat(result.changes.favorites.single().after)
            .isEqualTo(FavoriteEntity("foyer", "tf1:koh-lanta", 1796950000000, 1796950000000))
        assertThat(result.changes.dismissals).isEmpty()
        assertThat(result.rewriteRemote).isTrue() // the phone's file lacks the box's Koh-Lanta position
    }

    @Test
    fun `a deletion beats an older edit and a later edit beats a deletion, both ways`() {
        val foyer = mergedBothWays("delete-vs-edit").profile("foyer")

        // Deleted on the box after the phone's edit: deleted.
        assertThat(foyer.progress("tf1:koh-lanta-s24e3").deletedAt).isEqualTo(1797200000000)
        assertThat(foyer.favorite("tf1:koh-lanta").deletedAt).isEqualTo(1797200000000)
        // Deleted on the phone after the box's edit: deleted.
        assertThat(foyer.favorite("ftv:capitaine-marleau").deletedAt).isEqualTo(1797150000000)
        assertThat(foyer.dismissal("ftv:cesar-wagner").deletedAt).isEqualTo(1797100000000)
        // Edited on the phone after the box's deletion: back.
        assertThat(foyer.progress("tf1:star-academy-e12")).isEqualTo(
            SyncProgress("tf1:star-academy-e12", 95, 7200, 1797250000000, "tf1:star-academy", "Star Academy", "Prime 12"),
        )
        assertThat(foyer.dismissal("tf1:demain-nous-appartient"))
            .isEqualTo(SyncDismissal("tf1:demain-nous-appartient", "tf1:dna-e1841", 1797350000000))
        // Edited on the box after the phone's deletion: back.
        assertThat(foyer.progress("ftv:capitaine-marleau-s1e7").deletedAt).isNull()
        assertThat(foyer.progress("ftv:capitaine-marleau-s1e7").positionSeconds).isEqualTo(300)
    }

    @Test
    fun `a tombstone reaches the device as a dated trace`() {
        val result = merge("delete-vs-edit/phone.json", "delete-vs-edit/box.json")

        val unpin = result.changes.favorites.single { it.after?.showId == "tf1:koh-lanta" }
        assertThat(unpin.before).isEqualTo(FavoriteEntity("foyer", "tf1:koh-lanta", 1796000000000, 1796000000000))
        assertThat(unpin.after)
            .isEqualTo(FavoriteEntity("foyer", "tf1:koh-lanta", 1796000000000, 1797200000000, deletedAt = 1797200000000))
        assertThat(result.changes.progress.single { it.after?.episodeId == "tf1:koh-lanta-s24e3" }.after?.deletedAt)
            .isEqualTo(1797200000000)
    }

    @Test
    fun `a deleted profile drops its rows even when they changed later elsewhere`() {
        val merged = mergedBothWays("profile-deleted")

        val zoe = merged.profile(ZOE)
        assertThat(zoe.deletedAt).isEqualTo(1797200000000)
        assertThat(zoe.settings).isNull()
        assertThat(zoe.progress).isEmpty()
        assertThat(zoe.favorites).isEmpty()
        assertThat(zoe.dismissals).isEmpty()
    }

    @Test
    fun `a profile renamed after its deletion elsewhere comes back with its rows`() {
        val leo = mergedBothWays("profile-deleted").profile(LEO)

        assertThat(leo.deletedAt).isNull()
        assertThat(leo.name).isEqualTo("Léo M.")
        assertThat(leo.progress.map { it.episodeId }).containsExactly("m6:pekin-express-s18e4")
    }

    @Test
    fun `the phone deletes the profile the box deleted, rows and settings included`() {
        val changes = merge("profile-deleted/phone.json", "profile-deleted/box.json").changes

        assertThat(changes.profiles.map { it.after })
            .containsExactly(ProfileEntity(ZOE, "Zoé", 3, 1793000000000, 1797200000000, deletedAt = 1797200000000))
        assertThat(changes.settings.single { it.before?.profileId == ZOE }.after).isNull()
        assertThat(changes.progress.filter { it.before?.profileId == ZOE }.map { it.after }).containsExactly(null)
        assertThat(changes.favorites.filter { it.before?.profileId == ZOE }.map { it.after }).containsExactly(null)
        assertThat(changes.dismissals.filter { it.before?.profileId == ZOE }.map { it.after }).containsExactly(null)
    }

    @Test
    fun `the first connection merges both households without erasing anything`() {
        val merged = mergedBothWays("first-connection")

        assertThat(merged.profiles.filter { it.deletedAt == null }.map { it.id })
            .containsExactly("foyer", ANNA_BOX, ANNA_PHONE)
        assertThat(merged.profiles.map { it.name }).containsExactly("Foyer", "Anna", "Anna")
        val foyer = merged.profile("foyer")
        assertThat(foyer.progress.map { it.episodeId })
            .containsExactly("tf1:koh-lanta-s24e3", "ftv:capitaine-marleau-s1e7", "m6:pekin-express-s18e4")
        assertThat(foyer.progress("tf1:koh-lanta-s24e3").positionSeconds).isEqualTo(3000)
        assertThat(foyer.favorites.map { it.showId })
            .containsExactly("tf1:koh-lanta", "ftv:capitaine-marleau", "m6:pekin-express")
        assertThat(foyer.dismissals.map { it.showId }).containsExactly("ftv:cesar-wagner")
        assertThat(foyer.settings?.subtitlesOn).isFalse()
        assertThat(merged.profile(ANNA_BOX).progress).hasSize(1)
        assertThat(merged.profile(ANNA_PHONE).favorites).hasSize(1)
        assertThat(merged.profile(ANNA_PHONE).settings?.audio).isEqualTo("AUDIO_DESCRIPTION")
    }

    @Test
    fun `the first connection against an empty drive uploads everything and changes nothing here`() {
        val box = fixture("first-connection/box.json")

        val result = SyncMerge.merge(box, remote = null, now = NOW)

        assertThat(result.merged.copy(newestAt = 0)).isEqualTo(box.canonical())
        assertThat(result.merged.newestAt).isEqualTo(1797100000000) // the box's latest date
        assertThat(result.changes.isEmpty).isTrue()
        assertThat(result.rewriteRemote).isTrue()
    }

    @Test
    fun `more than five live profiles after a merge are all kept`() {
        val merged = mergedBothWays("many-profiles")

        assertThat(merged.profiles.count { it.deletedAt == null }).isEqualTo(8)
    }

    @Test
    fun `equal dates resolve the same way on every device, a tombstone first`() {
        val foyer = mergedBothWays("equal-timestamps").profile("foyer")

        assertThat(foyer.progress("tf1:koh-lanta-s24e3").deletedAt).isEqualTo(1797100000000)
        // Live against live, or tombstone against tombstone: the greater encoded row, a stable choice.
        assertThat(foyer.progress("ftv:cesar-wagner-s3e2").positionSeconds).isEqualTo(900)
        assertThat(foyer.favorite("tf1:koh-lanta").addedAt).isEqualTo(1796000000000)
        assertThat(foyer.name).isEqualTo("Maison")
        assertThat(foyer.colorIndex).isEqualTo(3)
        assertThat(foyer.settings?.subtitlesOn).isTrue()
    }

    @Test
    fun `tombstones older than 180 days are dropped at merge time`() {
        val result = merge("tombstone-gc/box.json", null)

        val foyer = result.merged.profile("foyer")
        // 2026-09: kept (the box's latest change is 2026-12-14, the GC counts from there).
        assertThat(foyer.progress.map { it.episodeId }).containsExactly("ftv:lupin-s1e1", "tf1:star-academy-e12")
        assertThat(foyer.favorites).isEmpty()
        assertThat(foyer.dismissals).isEmpty()
        assertThat(result.merged.profiles.map { it.id }).containsExactly("foyer")
        // ... and purged from this device.
        assertThat(result.changes.profiles.single().before?.id).isEqualTo(ANCIEN)
        assertThat(result.changes.profiles.single().after).isNull()
        assertThat(result.changes.progress.single().before?.episodeId).isEqualTo("tf1:the-voice-s13e1")
        assertThat(result.changes.progress.single().after).isNull()
        assertThat(result.changes.favorites.single().after).isNull()
        assertThat(result.changes.dismissals.single().after).isNull()
    }

    @Test
    fun `a tombstone at exactly 180 days is still kept`() {
        val at = NOW - SyncMerge.TOMBSTONE_TTL_MS
        val local = SyncDocument(
            profiles = listOf(
                SyncProfile(
                    "foyer", "Foyer", 0, 1, 1,
                    progress = listOf(SyncProgress("e1", 60, 3600, updatedAt = NOW)),
                    favorites = listOf(SyncFavorite("s1", 1, at, at), SyncFavorite("s2", 1, at - 1, at - 1)),
                ),
            ),
        )

        val merged = SyncMerge.merge(local, null, NOW).merged

        assertThat(merged.profile("foyer").favorites.map { it.showId }).containsExactly("s1")
    }

    @Test
    fun `a device offline for longer than the tombstones live brings the deleted row back`() {
        // The documented trade-off of the garbage collection: the box's « non vu » of 2026-05 is
        // gone, so the phone's older position of The Voice wins again.
        val merged = mergedBothWays("tombstone-gc")

        val voice = merged.profile("foyer").progress("tf1:the-voice-s13e1")
        assertThat(voice.deletedAt).isNull()
        assertThat(voice.positionSeconds).isEqualTo(1200)
    }

    @Test
    fun `merging a document with itself changes nothing and needs no upload`() {
        val box = SyncMerge.merge(fixture("conflict/box.json"), null, NOW).merged

        val result = SyncMerge.merge(box, box, NOW)

        assertThat(result.changes.isEmpty).isTrue()
        assertThat(result.rewriteRemote).isFalse()
    }

    @Test
    fun `a remote in another order is not rewritten for its order alone`() {
        val box = SyncMerge.merge(fixture("first-connection/box.json"), null, NOW).merged
        val shuffled = box.copy(profiles = box.profiles.reversed().map { it.copy(progress = it.progress.reversed()) })

        assertThat(SyncMerge.merge(box, shuffled, NOW).rewriteRemote).isFalse()
    }

    @Test
    fun `the dismissal change carries the profile it belongs to`() {
        val change = merge("delete-vs-edit/box.json", "delete-vs-edit/phone.json").changes.dismissals
            .single { it.after?.showId == "tf1:demain-nous-appartient" }

        assertThat(change.after).isEqualTo(UpNextDismissalEntity("foyer", "tf1:demain-nous-appartient", "tf1:dna-e1841", 1797350000000))
    }

    @Test
    fun `a Foyer renamed on an early device survives a late upgrade elsewhere, in both orders`() {
        // The phone upgraded to 1.1 eight days after the box renamed « Foyer »: its migration
        // Foyer is pristine (updatedAt 0) and never beats a real edit.
        val foyer = mergedBothWays("foyer-renamed-vs-late-upgrade").profile("foyer")

        assertThat(foyer.name).isEqualTo("Famille")
        assertThat(foyer.colorIndex).isEqualTo(2)
        assertThat(foyer.progress.map { it.episodeId }).containsExactly("tf1:koh-lanta-s24e3", "m6:pekin-express-s18e4")
    }

    @Test
    fun `a fresh install never brings back the Foyer the household deleted`() {
        val merged = mergedBothWays("foyer-deleted-vs-fresh-install")

        val foyer = merged.profile("foyer")
        assertThat(foyer.deletedAt).isEqualTo(1796428800000)
        // The rule: activity under a deleted Profile goes with it.
        assertThat(foyer.progress).isEmpty()
        assertThat(merged.profile(ANNA_BOX).deletedAt).isNull()
    }

    @Test
    fun `two pristine Foyers settle on the same one whatever the order`() {
        val box = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 2, createdAt = 1796083200000, updatedAt = 0)))
        val phone = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 4, createdAt = 1796860800000, updatedAt = 0)))

        val merged = SyncMerge.merge(box, phone, NOW).merged

        assertThat(SyncMerge.merge(phone, box, NOW).merged).isEqualTo(merged)
        assertThat(merged.profile("foyer").updatedAt).isEqualTo(0)
    }

    @Test
    fun `a Foyer recreated after every profile was deleted beats the tombstone once, then stays`() {
        // ProfileRepository recreates « Foyer » with the tombstone's creation date and a real
        // modification date, so it wins over the tombstone and is never taken for pristine.
        val tombstone = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 2, 1785000000000, 1797000000000, 1797000000000)))
        val recreated = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 3, 1785000000000, 1797100000000)))

        val first = SyncMerge.merge(recreated, tombstone, NOW)
        val second = SyncMerge.merge(recreated, first.merged, NOW)

        assertThat(first.merged.profile("foyer").deletedAt).isNull()
        assertThat(first.changes.isEmpty).isTrue()
        assertThat(first.rewriteRemote).isTrue()
        assertThat(second.changes.isEmpty).isTrue()
        assertThat(second.rewriteRemote).isFalse()
    }

    @Test
    fun `a clock years ahead does not collect tombstones the household still needs`() {
        val box = fixture("delete-vs-edit/box.json")
        val yearsAhead = NOW + 5 * 365 * 24 * 3600 * 1000L

        val merged = SyncMerge.merge(box, fixture("delete-vs-edit/phone.json"), yearsAhead).merged

        assertThat(merged).isEqualTo(mergedBothWays("delete-vs-edit"))
    }

    @Test
    fun `two clocks a few hours apart near the 180-day edge do not ping-pong a tombstone`() {
        val newest = NOW
        val edge = newest - SyncMerge.TOMBSTONE_TTL_MS + 3_600_000 // alive by the data, dead by a clock 2 h ahead
        fun device(vararg favorites: SyncFavorite) = SyncDocument(
            profiles = listOf(
                SyncProfile(
                    "foyer", "Foyer", 0, 1, 1,
                    progress = listOf(SyncProgress("e1", 60, 3600, updatedAt = newest)),
                    favorites = favorites.toList(),
                ),
            ),
        )
        val behind = device(SyncFavorite("s1", 1, edge, edge))
        val ahead = device()
        val nowBehind = newest
        val nowAhead = newest + 2 * 3_600_000

        val fromAhead = SyncMerge.merge(ahead, behind, nowAhead)
        val aheadApplied = fromAhead.merged
        val fromBehind = SyncMerge.merge(behind, aheadApplied, nowBehind)
        val again = SyncMerge.merge(aheadApplied, fromBehind.merged, nowAhead)

        assertThat(fromAhead.merged.profile("foyer").favorites).hasSize(1)
        assertThat(fromBehind.changes.isEmpty).isTrue()
        assertThat(fromBehind.rewriteRemote).isFalse()
        assertThat(again.changes.isEmpty).isTrue()
    }

    @Test
    fun `a device on 1_5_0 does not erase the region`() {
        fun foyer(region: SyncRegion?, settingsAt: Long) = SyncDocument(
            profiles = listOf(
                SyncProfile("foyer", "Foyer", 1, 1, 5, settings = SyncSettings(true, "FRENCH", "LARGE", "SEMI", null, settingsAt), region = region),
            ),
        )
        val here = foyer(SyncRegion("france-3-bretagne", null, 10), settingsAt = 6)

        // The older device renamed nothing, changed its subtitles later, and wrote no region.
        val result = SyncMerge.merge(here, foyer(region = null, settingsAt = 20), NOW)

        assertThat(result.merged.profile("foyer").region).isEqualTo(SyncRegion("france-3-bretagne", null, 10))
        assertThat(result.merged.profile("foyer").settings?.updatedAt).isEqualTo(20)
        assertThat(result.changes.regions).isEmpty()
        assertThat(result.rewriteRemote).isTrue()
        assertThat(SyncMerge.merge(here, result.merged, NOW).rewriteRemote).isFalse()
    }

    @Test
    fun `the later region wins, no region included, whoever edited the Profile last`() {
        fun foyer(updatedAt: Long, region: SyncRegion) =
            SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 1, 1, updatedAt, region = region)))
        val bretagne = foyer(updatedAt = 30, SyncRegion("france-3-bretagne", null, 10))
        val none = foyer(updatedAt = 5, SyncRegion(null, null, 20))

        for (merged in listOf(SyncMerge.merge(bretagne, none, NOW), SyncMerge.merge(none, bretagne, NOW)).map { it.merged }) {
            assertThat(merged.profile("foyer").region).isEqualTo(SyncRegion(null, null, 20))
            assertThat(merged.profile("foyer").updatedAt).isEqualTo(30)
        }
    }

    @Test
    fun `a region chosen on one device and a territory on another are both kept`() {
        fun foyer(region: SyncRegion) = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 1, 1, 5, region = region)))
        val box = foyer(SyncRegion("france-3-bretagne", null, regionAt = 10))
        val phone = foyer(SyncRegion(null, "la1ere-mayotte", territoryAt = 20))

        for (merged in listOf(SyncMerge.merge(box, phone, NOW), SyncMerge.merge(phone, box, NOW)).map { it.merged }) {
            assertThat(merged.profile("foyer").region).isEqualTo(SyncRegion("france-3-bretagne", "la1ere-mayotte", 10, 20))
        }
        // « Aucun », chosen later, takes the territory away and leaves the region.
        val none = foyer(SyncRegion(null, null, territoryAt = 30))
        assertThat(SyncMerge.merge(SyncMerge.merge(box, phone, NOW).merged, none, NOW).merged.profile("foyer").region)
            .isEqualTo(SyncRegion("france-3-bretagne", null, 10, 30))
    }

    @Test
    fun `a region counts in the household's newest date`() {
        val document = SyncDocument(profiles = listOf(SyncProfile("foyer", "Foyer", 1, 1, 5, region = SyncRegion("noa", null, 70))))

        assertThat(document.newestDate()).isEqualTo(70)
        val territory = SyncProfile("foyer", "Foyer", 1, 1, 5, region = SyncRegion(null, "la1ere-mayotte", territoryAt = 80))
        assertThat(SyncDocument(profiles = listOf(territory)).newestDate()).isEqualTo(80)
    }

    private fun merge(local: String, remote: String?): MergeResult =
        SyncMerge.merge(fixture(local), remote?.let(::fixture), NOW)

    /** The merged document of a scenario's box and phone, checked to be the same in both orders. */
    private fun mergedBothWays(scenario: String): SyncDocument {
        val boxFirst = merge("$scenario/box.json", "$scenario/phone.json").merged
        val phoneFirst = merge("$scenario/phone.json", "$scenario/box.json").merged
        assertThat(boxFirst).isEqualTo(phoneFirst)
        return boxFirst
    }

    companion object {
        /** 2026-12-15T00:00Z. */
        const val NOW = 1797292800000
        const val ZOE = "0b8e6f1c-2d4a-4c3b-9f1e-7a5d3c2b1e90"
        const val LEO = "5e2d9a47-1f3c-4b8a-a6d2-8c1f0e9b7d35"
        const val ANNA_BOX = "7f3c2a10-5b1e-4d8e-9a77-2c6d1e0b9f41"
        const val ANNA_PHONE = "c41e8d02-93aa-4f6b-b1c5-0e7d5a2f6c18"
        const val ANCIEN = "3d1f7b2e-6a9c-4e05-8b4d-f2a1c0e93d77"
    }
}

/** A Sync fixture decoded; fails the test when it does not read. */
fun fixture(name: String): SyncDocument = (SyncCodec.decode(syncFixture(name)) as SyncCodec.Decoded.Ok).document

fun SyncDocument.profile(id: String): SyncProfile = profiles.single { it.id == id }
fun SyncProfile.progress(episodeId: String): SyncProgress = progress.single { it.episodeId == episodeId }
fun SyncProfile.favorite(showId: String): SyncFavorite = favorites.single { it.showId == showId }
fun SyncProfile.dismissal(showId: String): SyncDismissal = dismissals.single { it.showId == showId }
