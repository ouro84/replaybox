package com.replaybox.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

/**
 * The key art at the top of Accueil and of a Programme page, on a phone held upright: full width,
 * at least [height] tall, under the status bar. [content] (title, metadata) sits on its lower edge
 * and pushes it taller rather than reaching the buttons at the top.
 */
@Composable
internal fun KeyArtHeader(url: String?, height: Dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.BottomStart) {
        Crossfade(url, Modifier.matchParentSize(), tween(Rb.BACKDROP_MS), label = "keyArt") { target ->
            if (target != null) {
                AsyncImage(
                    model = target,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    // Faces sit high, and a little right of centre on the art made for TV.
                    alignment = FACES,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // The status bar and the round buttons read over a bright sky.
        Box(Modifier.matchParentSize().background(TOP_SCRIM))
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = Rb.safeTop + TOP_BUTTONS)
                // From the text, not from the art: the title is at 7:1 over any image, on one line or two.
                .drawBehind {
                    val lead = SCRIM_LEAD.toPx() / size.height
                    drawRect(
                        Brush.verticalGradient(
                            0f to Rb.ground.copy(alpha = 0f),
                            lead to Rb.ground.copy(alpha = 0.72f),
                            lead + (1f - lead) * 0.5f to Rb.ground.copy(alpha = 0.92f),
                            1f to Rb.ground,
                        ),
                    )
                }
                .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = SCRIM_LEAD),
            content = content,
        )
    }
}

private val FACES = BiasAlignment(horizontalBias = 0.2f, verticalBias = -1f)

private val TOP_SCRIM = Brush.verticalGradient(0f to Rb.ground.copy(alpha = 0.5f), 0.3f to Rb.ground.copy(alpha = 0f))

/** The line of 48 dp round buttons under the status bar. */
private val TOP_BUTTONS = 48.dp

/** How far above the text the scrim starts. */
private val SCRIM_LEAD = 56.dp
