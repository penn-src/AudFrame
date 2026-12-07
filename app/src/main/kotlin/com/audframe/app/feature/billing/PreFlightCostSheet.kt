package com.audframe.app.feature.billing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.core.ai.config.AiMode
import com.audframe.core.domain.pipeline.PreFlightCostEstimate
import com.audframe.core.domain.pipeline.UsdRange
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.util.Locale

/**
 * Stage 0 pre-flight confirmation (SPEC 4.2). Material3 [ModalBottomSheet] runs in its own window,
 * so it hosts a local sibling ambient backdrop + [HazeState] so every [LiquidGlassCard] inside the
 * sheet renders real-time backdrop blur without touching the host Activity's HazeState.
 * "Confirm" is the only path that enqueues work; "Cancel" never enqueues anything.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PreFlightCostSheet(
    presentation: PreFlightPresentation,
    onConfirm: (skipNextTime: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var skipNext by rememberSaveable(presentation.sessionId, presentation.summaryOnly, presentation.presetId, presentation.skipConfirmationDefault) { mutableStateOf(presentation.skipConfirmationDefault) }
    val sheetBackdropHazeState = remember { HazeState() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        dragHandle = null,
    ) {
        Box(Modifier.fillMaxWidth()) {
            AudFrameAmbientBackdrop(
                modifier = Modifier
                    .matchParentSize()
                    .hazeSource(sheetBackdropHazeState, zIndex = 0f),
            )
            CompositionLocalProvider(
                LocalBackdropHazeState provides sheetBackdropHazeState,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BottomSheetDefaults.DragHandle()
                    PreFlightContent(
                        presentation = presentation,
                        skipNext = skipNext,
                        onSkipNextChange = { skipNext = it },
                        onConfirm = { onConfirm(skipNext) },
                        onCancel = onDismiss,
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        }
    }
}

@Composable
fun PreFlightContent(
    presentation: PreFlightPresentation,
    skipNext: Boolean,
    onSkipNextChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val estimate = presentation.estimate
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.preflight_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        if (presentation.isSessionMissing) {
            Text(stringResource(R.string.preflight_missing_session), color = MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.preflight_cancel)) }
            }
            return@Column
        }
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(
                stringResource(if (presentation.aiMode == AiMode.OFFLINE_FIXTURE) R.string.preflight_mode_offline else R.string.preflight_mode_live),
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }

        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.preflight_models_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ModelRow(stringResource(R.string.preflight_model_vision), presentation.visionModel, presentation.visionProvider)
                ModelRow(stringResource(R.string.preflight_model_asr), presentation.asrModel, presentation.asrProvider)
                ModelRow(stringResource(R.string.preflight_model_llm), presentation.llmModel, presentation.llmProvider)
            }
        }

        if (presentation.summaryOnly) {
            Text(stringResource(R.string.preflight_summary_only_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            stringResource(if (estimate.usesMapReduce) R.string.preflight_map_reduce_hint else R.string.preflight_single_pass_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        StageCard(
            title = stringResource(R.string.preflight_stage_vision),
            range = estimate.visionRange,
            offline = estimate.isOfflineFixture,
            pending = if (estimate.pendingPhotos > 0) stringResource(R.string.preflight_pending_photos, estimate.pendingPhotos) else null,
            cached = if (estimate.cachedPhotos > 0) stringResource(R.string.preflight_cached_photos, estimate.cachedPhotos) else null,
        )
        StageCard(
            title = stringResource(R.string.preflight_stage_asr),
            range = estimate.asrRange,
            offline = estimate.isOfflineFixture,
            pending = if (estimate.pendingSpeechSeconds > 0.0) stringResource(R.string.preflight_pending_speech, formatSeconds(estimate.pendingSpeechSeconds)) else null,
            cached = if (estimate.cachedChunks > 0) stringResource(R.string.preflight_cached_chunks, estimate.cachedChunks) else null,
        )
        StageCard(
            title = stringResource(R.string.preflight_stage_summary),
            range = estimate.summaryRange,
            offline = estimate.isOfflineFixture,
            pending = null,
            cached = null,
        )

        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.preflight_total_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatUsdRange(estimate.totalMinUsd, estimate.totalMaxUsd, estimate.isOfflineFixture), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    if (!estimate.isOfflineFixture) {
                        Text(stringResource(R.string.preflight_cny_range, formatCny(estimate.totalMinCny), formatCny(estimate.totalMaxCny)), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (estimate.usesMapReduce && !estimate.isOfflineFixture) {
                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text("Map-Reduce", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.preflight_skip_checkbox), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = skipNext, onCheckedChange = onSkipNextChange)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.preflight_cancel)) }
            Button(onClick = onConfirm, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.preflight_confirm)) }
        }
    }
}

@Composable
private fun ModelRow(label: String, model: String, provider: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(horizontalAlignment = Alignment.End) {
            Text(model.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (provider.isNotBlank()) Text(provider, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StageCard(title: String, range: UsdRange, offline: Boolean, pending: String?, cached: String?) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(formatUsdRange(range.minUsd, range.maxUsd, offline), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            pending?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            cached?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            if (pending == null && cached == null && offline) {
                Text(stringResource(R.string.preflight_free), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun formatUsdRange(minUsd: Double, maxUsd: Double, offline: Boolean): String =
    if (offline || maxUsd <= 0.0) stringResource(R.string.preflight_free)
    else stringResource(R.string.preflight_usd_range, formatUsd(minUsd), formatUsd(maxUsd))

internal fun formatUsd(usd: Double): String {
    val safe = if (usd.isFinite() && usd > 0.0) usd else 0.0
    return if (safe < 0.01) String.format(Locale.US, "%.4f", safe) else String.format(Locale.US, "%.2f", safe)
}

internal fun formatCny(cny: Double): String {
    val safe = if (cny.isFinite() && cny > 0.0) cny else 0.0
    return if (safe < 1.0) String.format(Locale.US, "%.2f", safe) else String.format(Locale.US, "%.1f", safe)
}

internal fun formatSeconds(seconds: Double): String {
    val total = if (seconds.isFinite() && seconds > 0.0) seconds.toInt() else 0
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}
