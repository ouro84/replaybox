package com.replaybox.core.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * The household converges: whichever device merges first, every device ends with the same
 * document, and merging it again changes nothing. Checked on every fixture pair and on random
 * documents built to collide (few keys, few dates, many ties and tombstones).
 */
class SyncConvergenceTest {

    private val scenarios = listOf(
        "conflict", "delete-vs-edit", "profile-deleted", "first-connection", "many-profiles", "equal-timestamps", "tombstone-gc",
        "foyer-renamed-vs-late-upgrade", "foyer-deleted-vs-fresh-install",
    )

    @Test
    fun `every fixture pair converges`() {
        for (scenario in scenarios) {
            checkConverges(fixture("$scenario/box.json"), fixture("$scenario/phone.json"), SyncMergeTest.NOW)
        }
    }

    @Test
    fun `random documents converge`() {
        val random = Random(20261215)
        repeat(500) {
            checkConverges(randomDocument(random), randomDocument(random), now = 3 * SyncMerge.TOMBSTONE_TTL_MS)
        }
    }

    private fun checkConverges(a: SyncDocument, b: SyncDocument, now: Long) {
        val ab = SyncMerge.merge(a, b, now)
        val ba = SyncMerge.merge(b, a, now)
        val merged = ab.merged

        assertThat(ba.merged).isEqualTo(merged)
        // Applying its changes takes each device to the merged document.
        assertThat(a.toRows().applied(ab.changes)).isEqualTo(merged.toRows())
        assertThat(b.toRows().applied(ba.changes)).isEqualTo(merged.toRows())
        // Merging again is a no-op, against either side or the result itself.
        val again = SyncMerge.merge(merged, merged, now)
        assertThat(again.merged).isEqualTo(merged)
        assertThat(again.changes.isEmpty).isTrue()
        assertThat(again.rewriteRemote).isFalse()
        for (side in listOf(a, b)) {
            val absorbed = SyncMerge.merge(merged, side, now)
            assertThat(absorbed.merged).isEqualTo(merged)
            assertThat(absorbed.changes.isEmpty).isTrue()
        }
        assertThat(SyncCodec.decode(SyncCodec.encode(merged))).isEqualTo(SyncCodec.Decoded.Ok(merged))
    }

    /** A household of up to 4 Profiles over few keys and dates (pristine Foyers included); some tombstones are past their 180 days. */
    private fun randomDocument(random: Random): SyncDocument {
        // Half-TTL steps: with the newest date at most 2.5 TTL, the oldest tombstones are past their 180 days.
        fun date() = random.nextLong(0, 6) * (SyncMerge.TOMBSTONE_TTL_MS / 2)
        fun deleted(at: Long) = if (random.nextInt(3) == 0) at else null
        val ids = listOf("foyer", "anna", "zoe", "leo").filter { random.nextBoolean() }
        return SyncDocument(
            profiles = ids.map { id ->
                val updatedAt = if (id == "foyer" && random.nextInt(4) == 0) 0 else date()
                val deletedAt = deleted(updatedAt)
                SyncProfile(
                    id, listOf("Foyer", "Anna", "Maison").random(random), random.nextInt(5), createdAt = 0, updatedAt,
                    deletedAt,
                    settings = if (deletedAt == null && random.nextBoolean()) {
                        SyncSettings(random.nextBoolean(), "FRENCH", listOf("LARGE", "XLARGE").random(random), "SEMI", null, date())
                    } else {
                        null
                    },
                    region = if (deletedAt == null && random.nextBoolean()) {
                        SyncRegion(
                            listOf("france-3-bretagne", "noa", null).random(random),
                            listOf("la1ere-mayotte", "la1ere-guyane", null).random(random),
                            date(),
                            date(),
                        )
                    } else {
                        null
                    },
                    progress = if (deletedAt != null) emptyList() else List(random.nextInt(4)) { it }.distinct().map { n ->
                        val at = date()
                        SyncProgress("e$n", random.nextLong(0, 3) * 60, 3600, at, showId = "s$n", deletedAt = deleted(at))
                    },
                    favorites = if (deletedAt != null) emptyList() else listOf("s1", "s2").filter { random.nextBoolean() }.map {
                        val at = date()
                        SyncFavorite(it, addedAt = random.nextLong(0, 2), updatedAt = at, deletedAt = deleted(at))
                    },
                    dismissals = if (deletedAt != null) emptyList() else listOf("s1", "s3").filter { random.nextBoolean() }.map {
                        val at = date()
                        SyncDismissal(it, "e${random.nextInt(3)}", at, deleted(at))
                    },
                )
            },
        )
    }
}

/** [this] rows after [changes], as a device would store them. */
fun SyncRows.applied(changes: LocalChanges): SyncRows {
    fun <K, T> Map<K, T>.with(changes: List<Change<T>>, key: (T) -> K): Map<K, T> {
        val rows = LinkedHashMap(this)
        for (change in changes) {
            change.before?.let { assertThat(rows.remove(key(it))).isEqualTo(it) }
            change.after?.let { rows[key(it)] = it }
        }
        return rows
    }
    return SyncRows(
        profiles.with(changes.profiles) { it.id },
        settings.with(changes.settings) { it.profileId },
        regions.with(changes.regions) { it.profileId },
        progress.with(changes.progress) { RowKey(it.profileId, it.episodeId) },
        favorites.with(changes.favorites) { RowKey(it.profileId, it.showId) },
        dismissals.with(changes.dismissals) { RowKey(it.profileId, it.showId) },
    )
}
