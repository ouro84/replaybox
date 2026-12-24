package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SeasonListTest {

    @Test
    fun `the list starts on its title, or one Episode before the one playing`() {
        // Unknown, first or second Épisode: from the title (item 0).
        for (index in listOf(-1, 0, 1)) assertThat(SeasonList.startItem(index)).isEqualTo(0)
        // The sixth Épisode is item 6 + 1 with the title: the fifth shows above it.
        assertThat(SeasonList.startItem(5)).isEqualTo(5)
    }

    @Test
    fun `captions on the framed video never fall under 14 dp`() {
        // 16:9 at the full width of a 412 dp phone.
        assertThat(412f * 9 / 16 * SubtitleSize.NORMAL.fraction * FRAMED_TEXT).isAtLeast(14f)
    }
}
