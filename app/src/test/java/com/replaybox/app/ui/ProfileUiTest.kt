package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.profile.Profile
import com.replaybox.core.profile.ProfileResult
import org.junit.Test

class ProfileUiTest {

    private fun profile(id: String, name: String = id.replaceFirstChar(Char::uppercase)) = Profile(id, name, colorIndex = 0)

    private val three = listOf(profile("foyer"), profile("anna"), profile("zoe"))

    @Test
    fun thePickerOpensAtColdStartOnlyWithTwoProfilesOrMore() {
        assertThat(ProfileUi.showPickerAtColdStart(0)).isFalse()
        assertThat(ProfileUi.showPickerAtColdStart(1)).isFalse()
        assertThat(ProfileUi.showPickerAtColdStart(2)).isTrue()
        assertThat(ProfileUi.showPickerAtColdStart(6)).isTrue()
    }

    @Test
    fun pickingTheCurrentProfileAtColdStartKeepsHome() {
        assertThat(ProfileUi.pickKeepsHome(PickerOrigin.COLD_START, "a", "a")).isTrue()
        assertThat(ProfileUi.pickKeepsHome(PickerOrigin.COLD_START, "b", "a")).isFalse()
        assertThat(ProfileUi.pickKeepsHome(PickerOrigin.RAIL, "a", "a")).isFalse()
    }

    @Test
    fun backKeepsThePickerAndItsFocusAtColdStart() {
        assertThat(ProfileUi.backClosesPicker(PickerOrigin.COLD_START)).isFalse()
        assertThat(ProfileUi.backClosesPicker(PickerOrigin.RAIL)).isTrue()
    }

    @Test
    fun theRailShowsTheAvatarOnlyWithTwoProfilesOrMore() {
        assertThat(ProfileUi.railShowsAvatar(1)).isFalse()
        assertThat(ProfileUi.railShowsAvatar(2)).isTrue()
    }

    @Test
    fun aProfileCanBeAddedBelowFiveOnly() {
        assertThat(ProfileUi.canAdd(1)).isTrue()
        assertThat(ProfileUi.canAdd(4)).isTrue()
        assertThat(ProfileUi.canAdd(5)).isFalse()
        // More than five after a Sync merge: still no « + ».
        assertThat(ProfileUi.canAdd(6)).isFalse()
    }

    @Test
    fun pickerFocusIsTheProfileJustCreatedElseTheCurrentOne() {
        assertThat(ProfileUi.pickerFocus(three, currentId = "anna", createdId = "zoe")).isEqualTo("zoe")
        assertThat(ProfileUi.pickerFocus(three, currentId = "anna", createdId = null)).isEqualTo("anna")
    }

    @Test
    fun pickerFocusFallsBackToTheFirstProfileThenToTheAddTile() {
        assertThat(ProfileUi.pickerFocus(three, currentId = "gone", createdId = "gone too")).isEqualTo("foyer")
        assertThat(ProfileUi.pickerFocus(emptyList(), currentId = "foyer", createdId = null)).isEqualTo(ProfileUi.ADD)
    }

    @Test
    fun optionsOfferRenameAndDeleteButNeverDeleteTheLastProfile() {
        assertThat(ProfileUi.options(profileCount = 3))
            .containsExactly(ProfileOption.RENAME, ProfileOption.DELETE).inOrder()
        assertThat(ProfileUi.options(profileCount = 1)).containsExactly(ProfileOption.RENAME)
    }

    @Test
    fun focusAfterADeleteGoesToTheNextRowElseThePreviousOne() {
        assertThat(ProfileUi.focusAfterDelete(three, "anna")).isEqualTo("zoe")
        assertThat(ProfileUi.focusAfterDelete(three, "zoe")).isEqualTo("anna")
        assertThat(ProfileUi.focusAfterDelete(listOf(profile("foyer")), "foyer")).isEqualTo(ProfileUi.ADD)
        assertThat(ProfileUi.focusAfterDelete(three, "gone")).isEqualTo("foyer")
    }

    @Test
    fun deletingTheCurrentProfileIsTheOneThatSwitches() {
        assertThat(ProfileUi.deleteSwitches(currentId = "anna", deletedId = "anna")).isTrue()
        assertThat(ProfileUi.deleteSwitches(currentId = "anna", deletedId = "zoe")).isFalse()
    }

    @Test
    fun theInitialIsTheFirstLetterInUpperCase() {
        assertThat(ProfileUi.initial("zoé")).isEqualTo("Z")
        assertThat(ProfileUi.initial("élise")).isEqualTo("É")
        assertThat(ProfileUi.initial("  anna")).isEqualTo("A")
        assertThat(ProfileUi.initial("")).isEqualTo("")
    }

    @Test
    fun anyStoredColourIndexMapsIntoThePalette() {
        assertThat(ProfileUi.colorSlot(0)).isEqualTo(0)
        assertThat(ProfileUi.colorSlot(4)).isEqualTo(4)
        assertThat(ProfileUi.colorSlot(7)).isEqualTo(2)
        assertThat(ProfileUi.colorSlot(-1)).isEqualTo(4)
    }

    @Test
    fun aNewProfileTakesAColourNoLiveProfileWears() {
        repeat(20) { seed ->
            val color = ProfileUi.newColor(listOf(0, 1, 3, 4), kotlin.random.Random(seed))
            assertThat(color).isEqualTo(2)
        }
        assertThat(ProfileUi.newColor(listOf(0, 1, 2, 3, 4), kotlin.random.Random(1))).isIn(0 until 5)
        assertThat(ProfileUi.newColor(listOf(5, 6, 7, 8), kotlin.random.Random(1))).isEqualTo(4)
    }

    @Test
    fun eachRefusalNamesItsMessage() {
        assertThat(ProfileUi.message(ProfileResult.InvalidName)).isEqualTo(NameMessage.EMPTY)
        assertThat(ProfileUi.message(ProfileResult.NameTaken)).isEqualTo(NameMessage.TAKEN)
        assertThat(ProfileUi.message(ProfileResult.LimitReached)).isEqualTo(NameMessage.LIMIT)
        assertThat(ProfileUi.message(ProfileResult.Done(profile("anna")))).isNull()
    }
}

class NameKeyboardTest {

    private fun letter(char: Char) = KeyboardKey.Letter(char)

    private fun typeAll(text: String, from: String = ""): String = text.fold(from) { name, char ->
        NameKeyboard.type(name, if (char == ' ') KeyboardKey.Space else letter(char.uppercaseChar().takeIf { it in 'A'..'Z' } ?: char))
    }

    @Test
    fun theSearchKeysThenTwoAccentRowsThenTheWideKeys() {
        val rows = NameKeyboard.rows

        assertThat(rows).hasSize(9)
        assertThat(rows.take(6)).isEqualTo(SearchKeyboard.rows.take(6))
        val accents = rows.subList(6, 8).flatten().map { (it as KeyboardKey.Letter).char }.joinToString("")
        assertThat(accents).isEqualTo("éèêëàâçîïôù-")
        assertThat(rows.last()).containsExactly(KeyboardKey.Space, KeyboardKey.Delete).inOrder()
    }

    @Test
    fun eachWordStartsWithACapital() {
        assertThat(typeAll("marie claire")).isEqualTo("Marie Claire")
        assertThat(typeAll("jean-pierre")).isEqualTo("Jean-Pierre")
        assertThat(typeAll("élise")).isEqualTo("Élise")
        assertThat(typeAll("zoé")).isEqualTo("Zoé")
    }

    @Test
    fun spaceAndHyphenNeverLeadNorDouble() {
        assertThat(NameKeyboard.type("", KeyboardKey.Space)).isEqualTo("")
        assertThat(NameKeyboard.type("", letter('-'))).isEqualTo("")
        assertThat(NameKeyboard.type("Anna ", KeyboardKey.Space)).isEqualTo("Anna ")
        assertThat(NameKeyboard.type("Anna-", letter('-'))).isEqualTo("Anna-")
        assertThat(NameKeyboard.type("Anna ", letter('-'))).isEqualTo("Anna ")
        assertThat(NameKeyboard.type("Anna-", KeyboardKey.Space)).isEqualTo("Anna-")
    }

    @Test
    fun theNameStopsAtTwentyCharacters() {
        val full = "Abcdefghijklmnopqrst"

        assertThat(NameKeyboard.type(full, letter('U'))).isEqualTo(full)
        assertThat(NameKeyboard.type(full, KeyboardKey.Space)).isEqualTo(full)
        assertThat(NameKeyboard.type(full, KeyboardKey.Delete)).isEqualTo("Abcdefghijklmnopqrs")
        assertThat(NameKeyboard.type("", KeyboardKey.Delete)).isEqualTo("")
    }

    @Test
    fun theNativeKeyboardTextIsCutAtTwentyCharacters() {
        assertThat(NameKeyboard.fromText("a".repeat(25))).hasLength(20)
        assertThat(NameKeyboard.fromText("Zoé")).isEqualTo("Zoé")
    }

    @Test
    fun theLastColumnHoldsTheRightEdgeKeys() {
        val last = NameKeyboard.rows.flatten().filter(NameKeyboard::isLastColumn)

        assertThat(last).containsExactly(
            letter('F'), letter('L'), letter('R'), letter('X'), letter('3'), letter('9'),
            letter('â'), letter('-'), KeyboardKey.Delete,
        ).inOrder()
    }

    @Test
    fun `the picker holds on two rows of three in portrait, on one elsewhere`() {
        assertThat(ProfileUi.pickerTilesPerRow(portrait = true, tiles = 6)).isEqualTo(3)
        assertThat(ProfileUi.pickerTilesPerRow(portrait = false, tiles = 6)).isEqualTo(6)
        assertThat(ProfileUi.pickerTilesPerRow(portrait = false, tiles = 0)).isEqualTo(1)
    }
}
