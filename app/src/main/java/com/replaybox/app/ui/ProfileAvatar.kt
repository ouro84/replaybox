package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Picker tile and name entry preview (DESIGN.md « Avatar »). */
internal val AVATAR_LARGE = 120.dp

/** Paramètres > Profils rows and the nav rail (the rail pill height). */
internal val AVATAR_SMALL = 48.dp

/**
 * A Profil's avatar (DESIGN.md « Avatar »): the first letter of its name in Paper White on its
 * palette colour ([Rb.avatars]). Square with the card corners, or [round] in the nav rail. The
 * letter is Display on the picker and name entry avatars, Rail Title on the small and rail ones; decorative for TalkBack
 * (the name is always written next to it).
 */
@Composable
internal fun ProfileAvatar(
    name: String,
    colorIndex: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    round: Boolean = false,
) {
    Box(
        modifier
            .size(size)
            .background(Rb.avatars[ProfileUi.colorSlot(colorIndex)], if (round) CircleShape else Rb.cardShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = ProfileUi.initial(name),
            // Decorative: TalkBack reads the name next to it, never the letter alone.
            modifier = Modifier.clearAndSetSemantics { },
            style = if (round || size <= AVATAR_SMALL) RbType.railTitle else RbType.display,
            color = Rb.text,
            maxLines = 1,
        )
    }
}

/**
 * The « + » plate (picker tile, « Ajouter un Profil » row): a Mist plus glyph on [plate], Raised
 * Slate by default (Slate Surface on a focused row, which is Raised Slate itself).
 */
@Composable
internal fun AddAvatar(size: Dp, modifier: Modifier = Modifier, plate: Color = Rb.surfaceRaised) {
    Box(modifier.size(size).background(plate, Rb.cardShape), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Filled.Add,
            contentDescription = null,
            tint = Rb.textSecondary,
            modifier = Modifier.size(if (size > AVATAR_SMALL) 48.dp else 24.dp),
        )
    }
}
