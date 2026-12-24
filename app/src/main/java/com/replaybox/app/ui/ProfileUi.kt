package com.replaybox.app.ui

import com.replaybox.core.profile.Profile
import com.replaybox.core.profile.ProfileResult
import com.replaybox.core.profile.Profiles

/** What the Options dialog of a Profil row offers, after « Annuler ». */
enum class ProfileOption { RENAME, DELETE }

/** The name entry's error line (Soft Coral). */
enum class NameMessage { EMPTY, TAKEN, LIMIT }

/**
 * The rules of the Profil screens (picker « Qui regarde ? », nav rail avatar, Paramètres >
 * Profils, name entry), kept out of Compose so they are unit-tested (DESIGN.md « Profils »).
 */
object ProfileUi {

    /** Tiles on a row of « Qui regarde ? »: three on a phone held upright, else all of them. */
    fun pickerTilesPerRow(portrait: Boolean, tiles: Int): Int = if (portrait) 3 else tiles.coerceAtLeast(1)
    /** Focus key of the « + » tile of the picker and of the « Ajouter un Profil » row. */
    const val ADD = "profile:add"

    /** The picker opens on a cold start only when there is someone to choose (2 Profils or more). */
    fun showPickerAtColdStart(profileCount: Int): Boolean = profileCount >= 2

    /**
     * Picking the Profil already current at a cold start only closes the picker: the Home loading
     * underneath is already this Profil's. From the rail, a pick always starts Home over.
     */
    fun pickKeepsHome(origin: PickerOrigin?, pickedId: String, currentId: String): Boolean =
        origin == PickerOrigin.COLD_START && pickedId == currentId

    /** The picker's Back lets focus go only when it closes the picker (from the rail). */
    fun backClosesPicker(origin: PickerOrigin?): Boolean = origin != PickerOrigin.COLD_START

    /** One Profil needs no switch: the rail keeps its four destinations. */
    fun railShowsAvatar(profileCount: Int): Boolean = profileCount >= 2

    /** The « + » tile and the « Ajouter un Profil » row show below [Profiles.MAX_LIVE] only. */
    fun canAdd(profileCount: Int): Boolean = profileCount < Profiles.MAX_LIVE

    /**
     * The picker's initial focus: the Profil just created (back from « Nouveau Profil »), else the
     * current one (the last used on this device), else the first; the « + » tile with none.
     */
    fun pickerFocus(profiles: List<Profile>, currentId: String, createdId: String?): String {
        val ids = profiles.map { it.id }
        return createdId?.takeIf { it in ids }
            ?: currentId.takeIf { it in ids }
            ?: ids.firstOrNull()
            ?: ADD
    }

    /** « Renommer », then « Supprimer » unless it is the last Profil (never deleted). */
    fun options(profileCount: Int): List<ProfileOption> =
        if (profileCount > 1) listOf(ProfileOption.RENAME, ProfileOption.DELETE) else listOf(ProfileOption.RENAME)

    /** After deleting [deletedId] from [before]: the row below it, else the row above, else « Ajouter ». */
    fun focusAfterDelete(before: List<Profile>, deletedId: String): String {
        val index = before.indexOfFirst { it.id == deletedId }
        if (index < 0) return before.firstOrNull()?.id ?: ADD
        return before.getOrNull(index + 1)?.id ?: before.getOrNull(index - 1)?.id ?: ADD
    }

    /** Deleting the current Profil switches this device to another one (ProfileRepository.delete). */
    fun deleteSwitches(currentId: String, deletedId: String): Boolean = currentId == deletedId

    /** The avatar's letter: the first one of the name, in upper case. */
    fun initial(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return ""
        val end = trimmed.offsetByCodePoints(0, 1)
        return trimmed.substring(0, end).uppercase()
    }

    /** A stored colour index (a Sync may bring any) mapped into the [Profiles.COLOR_COUNT] palette. */
    fun colorSlot(colorIndex: Int): Int = Math.floorMod(colorIndex, Profiles.COLOR_COUNT)

    /**
     * The colour of a new Profil: random among the palette colours no live Profil wears yet, so
     * avatars side by side differ; random among all five once each is taken.
     */
    fun newColor(taken: List<Int>, random: kotlin.random.Random): Int = Profiles.newColor(taken, random)

    /** The error line of a refused create or rename; null when it went through. */
    fun message(result: ProfileResult): NameMessage? = when (result) {
        ProfileResult.InvalidName -> NameMessage.EMPTY
        ProfileResult.NameTaken -> NameMessage.TAKEN
        ProfileResult.LimitReached -> NameMessage.LIMIT
        else -> null
    }
}

/**
 * The D-pad keyboard of the name entry (box): the Search keys (A–Z, 0–9), two accent rows for
 * French names, then « Espace » and « Effacer ». Each word starts with a capital (after a space or
 * a hyphen); the name stops at [Profiles.NAME_MAX_LENGTH] characters.
 */
object NameKeyboard {
    private val accentRows: List<List<KeyboardKey>> =
        listOf("éèêëàâ", "çîïôù-").map { row -> row.map { KeyboardKey.Letter(it) } }

    val rows: List<List<KeyboardKey>> =
        SearchKeyboard.rows.dropLast(1) + accentRows + listOf(SearchKeyboard.rows.last())

    val first: KeyboardKey = rows.first().first()

    private const val HYPHEN = '-'

    /** The name after pressing [key]: no leading or doubled separator, nothing past the limit. */
    fun type(name: String, key: KeyboardKey): String {
        val full = name.codePointCount(0, name.length) >= Profiles.NAME_MAX_LENGTH
        val afterSeparator = name.isEmpty() || name.endsWith(' ') || name.endsWith(HYPHEN)
        return when (key) {
            KeyboardKey.Delete -> if (name.isEmpty()) name else name.substring(0, name.offsetByCodePoints(name.length, -1))
            KeyboardKey.Space -> if (full || afterSeparator) name else "$name "
            is KeyboardKey.Letter -> when {
                full -> name
                key.char == HYPHEN -> if (afterSeparator) name else name + HYPHEN
                afterSeparator -> name + key.char.uppercaseChar()
                else -> name + key.char.lowercaseChar()
            }
        }
    }

    /** The native keyboard's text (mobile): kept as typed, cut at the limit. */
    fun fromText(text: String): String {
        val count = text.codePointCount(0, text.length)
        if (count <= Profiles.NAME_MAX_LENGTH) return text
        return text.substring(0, text.offsetByCodePoints(0, Profiles.NAME_MAX_LENGTH))
    }

    /** Keys of the right-hand edge: RIGHT from them reaches « Enregistrer ». */
    fun isLastColumn(key: KeyboardKey): Boolean = rows.any { row -> row.last() == key }
}
