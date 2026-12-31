package com.replaybox.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.LiveChannelId

internal fun dialsFrom(top: Screen, covered: Boolean): Boolean = false

@Composable
internal fun LiveDialHost(
    enabled: Boolean,
    live: LiveCatalog?,
    onOpen: (LiveChannelId) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) = Box(modifier, content = content)
