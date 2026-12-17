package com.replaybox.core.profile

/**
 * Profil (glossary): a person or a use of the household. Carries its own Progression, pins,
 * « À suivre » dismissals and subtitle / audio settings; credentials and max quality stay
 * device-wide. [colorIndex] picks the avatar colour in the DESIGN.md palette (0 until
 * [Profiles.COLOR_COUNT]).
 */
data class Profile(
    val id: String,
    val name: String,
    val colorIndex: Int,
    val createdAt: Long = 0,
)

object Profiles {
    /**
     * Id of the Profile today's data becomes. Fixed on every device so the Sync (1.1.1) merges
     * the households' « Foyer » without a duplicate.
     */
    const val FOYER_ID = "foyer"

    /**
     * Name of the « Foyer » Profile when it is created (migration v7 → v8, fresh install). A stored
     * value the household can rename, not a UI label: it does not come from strings.xml.
     */
    const val DEFAULT_NAME = "Foyer"

    /**
     * `updatedAt` of a « Foyer » nobody edited: the migration's, a fresh install's and the 1.0
     * settings imported into it. The Sync's last write wins, so a pristine row loses to any real
     * edit (a rename on another device, a deletion of « Foyer » by the household) and two pristine
     * Foyers settle by the merge's tie-break. A device upgrading or installed late never undoes
     * what the household did.
     */
    const val PRISTINE_AT = 0L

    /** Live Profiles a device creates at most (more may exist after a Sync merge: kept, creation refused). */
    const val MAX_LIVE = 5

    /** Longest name, in characters, after trimming. */
    const val NAME_MAX_LENGTH = 20

    /** Avatar colours of the DESIGN.md palette a Profile draws from. */
    const val COLOR_COUNT = 5

    /**
     * The colour of a new Profile: random among the [COLOR_COUNT] colours no live Profile wears
     * yet ([taken], any stored index, a Sync may bring one out of range), so the five Profiles a
     * device allows all differ; random among all of them once each is taken (after a Sync merge).
     */
    fun newColor(taken: List<Int>, random: kotlin.random.Random): Int {
        val used = taken.mapTo(HashSet()) { Math.floorMod(it, COLOR_COUNT) }
        val free = (0 until COLOR_COUNT).filter { it !in used }
        return if (free.isEmpty()) random.nextInt(COLOR_COUNT) else free[random.nextInt(free.size)]
    }
}
