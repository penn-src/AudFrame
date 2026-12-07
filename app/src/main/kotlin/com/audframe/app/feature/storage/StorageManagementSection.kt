package com.audframe.app.feature.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.core.domain.storage.SessionAudioUsage

/**
 * Storage management section embedded in SettingsScreen's LazyColumn (M4.3).
 * Emits items directly into the host LazyColumn (no nested scrolling) and never applies `hazeEffect`.
 */
fun LazyListScope.storageManagementSection(
    state: StorageManagementUiState,
    onEvent: (StorageManagementUiEvent) -> Unit,
) {
    item(key = "storage-header", contentType = "storage") {
        Column {
            Text(
                stringResource(R.string.storage_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.storage_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item(key = "storage-summary", contentType = "storage") {
        StorageOverviewCard(state = state, onRefresh = { onEvent(StorageManagementUiEvent.Refresh) })
    }
    val archivable = state.overview.archivableItems
    if (archivable.isEmpty()) {
        item(key = "storage-empty", contentType = "storage") {
            StorageEmptyCard()
        }
    } else {
        items(archivable, key = { "storage-${it.session.id}" }, contentType = { "storage-session" }) { usage ->
            ArchivableSessionRowCard(
                usage = usage,
                isInspecting = state.isInspectingSessionId == usage.session.id,
                busy = state.isInspectingSessionId != null || state.isArchiving,
                onRequestArchive = { onEvent(StorageManagementUiEvent.RequestArchive(usage.session.id)) },
            )
        }
    }
}

@Composable
private fun StorageOverviewCard(
    state: StorageManagementUiState,
    onRefresh: () -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.storage_total_audio),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        AudioArchivePolicy.formatReclaimableSize(state.overview.totalAudioBytes),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !state.isLoading && !state.isArchiving) {
                    if (state.isLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.storage_refresh))
                    }
                }
            }
            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    stringResource(R.string.storage_archivable_count, state.overview.archivableSessionCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(R.string.storage_archived_count, state.overview.archivedSessionCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StorageEmptyCard() {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.storage_empty_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.storage_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ArchivableSessionRowCard(
    usage: SessionAudioUsage,
    isInspecting: Boolean,
    busy: Boolean,
    onRequestArchive: () -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    usage.session.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(
                        R.string.storage_session_meta,
                        AudioArchivePolicy.formatReclaimableSize(usage.audioBytes),
                        usage.audioFileCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onRequestArchive, enabled = !busy) {
                if (isInspecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.archive_action_only_audio))
                }
            }
        }
    }
}
