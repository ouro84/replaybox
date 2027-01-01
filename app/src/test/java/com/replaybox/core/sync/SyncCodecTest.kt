package com.replaybox.core.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The Sync document on the wire: versioned, forward compatible, never trusted blindly. */
class SyncCodecTest {

    @Test
    fun `unknown fields at every level are ignored`() {
        val decoded = SyncCodec.decode(syncFixture("unknown-fields.json"))

        val document = (decoded as SyncCodec.Decoded.Ok).document
        val foyer = document.profiles.single()
        assertThat(foyer.id).isEqualTo("foyer")
        assertThat(foyer.settings?.subtitleSize).isEqualTo("LARGE")
        assertThat(foyer.progress.single().positionSeconds).isEqualTo(1834)
        assertThat(foyer.progress.single().episodeTitle).isEqualTo("Épisode 3")
        assertThat(foyer.favorites.single().showId).isEqualTo("tf1:koh-lanta")
        assertThat(foyer.dismissals.single().episodeId).isEqualTo("ftv:cesar-wagner-s3e2")
    }

    @Test
    fun `a newer format is refused whatever its shape`() {
        assertThat(SyncCodec.decode(syncFixture("newer-format.json"))).isEqualTo(SyncCodec.Decoded.TooNew(2))
    }

    @Test
    fun `a broken or shapeless file is unreadable`() {
        assertThat(SyncCodec.decode(syncFixture("unreadable.json"))).isInstanceOf(SyncCodec.Decoded.Unreadable::class.java)
        assertThat(SyncCodec.decode("""{"profiles": []}""")).isInstanceOf(SyncCodec.Decoded.Unreadable::class.java)
        assertThat(SyncCodec.decode("""{"format": 0, "profiles": []}""")).isInstanceOf(SyncCodec.Decoded.Unreadable::class.java)
        assertThat(SyncCodec.decode("""{"format": 1, "profiles": [{"id": "foyer"}]}"""))
            .isInstanceOf(SyncCodec.Decoded.Unreadable::class.java)
        assertThat(SyncCodec.decode("[1, 2]")).isInstanceOf(SyncCodec.Decoded.Unreadable::class.java)
    }

    @Test
    fun `a document without profiles is an empty household`() {
        assertThat(SyncCodec.decode("""{"format": 1}""")).isEqualTo(SyncCodec.Decoded.Ok(SyncDocument()))
    }

    @Test
    fun `encoding is canonical and round-trips`() {
        val document = SyncDocument(
            profiles = listOf(
                SyncProfile(
                    "zoe", "Zoé", 3, createdAt = 20, updatedAt = 20,
                    favorites = listOf(SyncFavorite("s2", 5, 5), SyncFavorite("s1", 4, 9, deletedAt = 9)),
                ),
                SyncProfile(
                    "foyer", "Foyer", 1, createdAt = 10, updatedAt = 10,
                    settings = SyncSettings(false, "HEARING_IMPAIRED", "XLARGE", "OUTLINE", "ORIGINAL", 30),
                    progress = listOf(SyncProgress("e2", 60, 3600, 40), SyncProgress("e1", 754, null, 50, showId = "s1")),
                    dismissals = listOf(SyncDismissal("s9", "e9", 12)),
                ),
            ),
        )
        val shuffled = document.copy(profiles = document.profiles.reversed().map { it.copy(progress = it.progress.reversed()) })

        val text = SyncCodec.encode(document)

        assertThat(SyncCodec.encode(shuffled)).isEqualTo(text)
        assertThat(text).startsWith("""{"format":1,"newestAt":0,"profiles":[{"id":"foyer"""")
        assertThat(SyncCodec.decode(text)).isEqualTo(SyncCodec.Decoded.Ok(document.canonical()))
    }

    @Test
    fun `a region survives the file, and a document without one reads as no choice`() {
        val chosen = SyncProfile("foyer", "Foyer", 1, 10, 10, region = SyncRegion("france-3-bretagne", "la1ere-mayotte", 40, 41))

        assertThat(SyncCodec.decode(SyncCodec.encode(SyncDocument(profiles = listOf(chosen)))))
            .isEqualTo(SyncCodec.Decoded.Ok(SyncDocument(profiles = listOf(chosen))))
        assertThat(fixture("conflict/box.json").profile("foyer").region).isNull()
    }

    /**
     * 1.1.2 has this same codec: Arte's ids are plain strings in the fields it knows, so the
     * format and the shape must not move for them.
     */
    @Test
    fun `Arte rows keep the format and the shape 1_1_2 reads`() {
        val profile = SyncProfile(
            "foyer", "Foyer", 1, createdAt = 10, updatedAt = 10,
            progress = listOf(SyncProgress("arte:098037-001-A", 754, 2647, 50, "arte:RC-021790", "Les hautes herbes", "Les hautes herbes (1/3)")),
            favorites = listOf(SyncFavorite("arte:RC-014095", 5, 5)),
            dismissals = listOf(SyncDismissal("arte:RC-014095", "arte:130432-081-A", 12)),
        )

        val text = SyncCodec.encode(SyncDocument(profiles = listOf(profile)))

        assertThat(SyncCodec.FORMAT).isEqualTo(1)
        assertThat(text).contains(""""showId":"arte:RC-021790"""")
        assertThat(SyncCodec.decode(text)).isEqualTo(SyncCodec.Decoded.Ok(SyncDocument(profiles = listOf(profile))))
    }
}

/** A Sync fixture (`src/test/resources/sync/`), as written to the Drive. */
fun syncFixture(name: String): String =
    SyncCodecTest::class.java.getResourceAsStream("/sync/$name")!!.readBytes().toString(Charsets.UTF_8)
