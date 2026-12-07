package com.audframe.app.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LiquidGlassChromeSurface
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.domain.search.SearchHighlightMatcher
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@Composable
fun GlobalSearchOverlay(
    state: GlobalSearchUiState,
    onEvent: (GlobalSearchUiEvent) -> Unit,
) {
    val searchBackdropHazeState = remember { HazeState() }
    val searchHazeState = remember { HazeState() }
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var searchBarHeight by remember { mutableStateOf(statusBarTop + 96.dp) }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
    ) {
        // Layer 0: opaque theme base + ambient aurora glows (z=0).
        AudFrameAmbientBackdrop(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(searchBackdropHazeState, zIndex = 0f)
                .hazeSource(searchHazeState, zIndex = 0f),
        )
        // Layer 1: scrollable search results (z=1); cards sample sibling searchBackdropHazeState.
        Box(
            Modifier
                .fillMaxSize()
                .imePadding()
                .hazeSource(searchHazeState, zIndex = 1f),
        ) {
            CompositionLocalProvider(
                LocalBackdropHazeState provides searchBackdropHazeState,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            ) {
                when {
                    state.query.isBlank() -> SearchMessage(stringResource(R.string.search_start), searchBarHeight)
                    state.isLoading -> Box(Modifier.fillMaxWidth().padding(top = searchBarHeight + 40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    state.isEmptyResult -> SearchMessage(stringResource(R.string.search_empty), searchBarHeight)
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            top = searchBarHeight + 4.dp,
                            end = 16.dp,
                            bottom = 40.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.results, key = { "${it.sessionId}:${it.sourceType}:${it.targetId}" }) { hit ->
                            LiquidGlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onEvent(GlobalSearchUiEvent.OpenHit(hit)) },
                            ) {
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                            Text(stringResource(sourceLabel(hit.sourceType)), Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                        Text(" · " + formatSearchTime(hit.offsetMs),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                                    }
                                    Text(hit.sessionTitle, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                                        style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                                    Text(highlighted(hit.snippet, state.query), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 5.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        // Layer 2: floating search capsule chrome sampling searchHazeState (z=0 and z=1).
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (size.height > 0) {
                        searchBarHeight = with(density) { size.height.toDp() }
                    }
                }
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            LiquidGlassChromeSurface(
                hazeState = searchHazeState,
                hazeEnabled = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onEvent(GlobalSearchUiEvent.Close) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.search_back)) }
                    TextField(
                        value = state.query,
                        onValueChange = { onEvent(GlobalSearchUiEvent.UpdateQuery(it)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = {
                            if (state.query.isNotEmpty()) IconButton(onClick = { onEvent(GlobalSearchUiEvent.Clear) }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.search_clear))
                            }
                        },
                        placeholder = { Text(stringResource(R.string.search_hint)) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(message: String, topPadding: Dp) {
    Text(
        message,
        Modifier.fillMaxWidth().padding(start = 48.dp, top = topPadding + 36.dp, end = 48.dp, bottom = 48.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge,
    )
}

private fun sourceLabel(type: SearchSourceType) = when (type) {
    SearchSourceType.TITLE -> R.string.search_source_title
    SearchSourceType.TRANSCRIPT -> R.string.search_source_transcript
    SearchSourceType.VISION -> R.string.search_source_vision
    SearchSourceType.NOTE -> R.string.search_source_note
    SearchSourceType.ANCHOR_NOTE -> R.string.search_source_anchor_note
}

@Composable
private fun highlighted(text: String, query: String) = buildAnnotatedString {
    append(text)
    SearchHighlightMatcher.findHighlightRanges(text, query.trim()).forEach { range ->
        addStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold), range.first, range.last + 1)
    }
}

private fun formatSearchTime(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L) / 1_000L)
    return if (seconds >= 3_600) "%d:%02d:%02d".format(seconds / 3_600, seconds % 3_600 / 60, seconds % 60)
    else "%02d:%02d".format(seconds / 60, seconds % 60)
}
