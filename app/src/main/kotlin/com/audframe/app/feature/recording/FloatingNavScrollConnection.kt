package com.audframe.app.feature.recording

import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/** No per-pixel value escapes this connection; only the discrete compact boolean is observed by Compose. */
fun floatingNavNestedScrollConnection(
    logic: FloatingNavScrollLogic,
    onCompactChange: (Boolean) -> Unit,
): NestedScrollConnection = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: androidx.compose.ui.geometry.Offset,
        available: androidx.compose.ui.geometry.Offset,
        source: NestedScrollSource,
    ): androidx.compose.ui.geometry.Offset {
        if (logic.onScroll(-consumed.y)) onCompactChange(logic.compact)
        return androidx.compose.ui.geometry.Offset.Zero
    }
}
