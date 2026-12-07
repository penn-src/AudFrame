package com.audframe.app.feature.billing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.core.domain.pipeline.CostBucket
import com.audframe.core.domain.pipeline.CostLedgerReport
import com.audframe.core.domain.pipeline.SessionCostBreakdown

/**
 * Spend dashboard rendered inside SettingsScreen's LazyColumn. Emits items directly into the host
 * list (no nested scrollable); every card is a plain [LiquidGlassCard] and never applies `hazeEffect`.
 */
fun LazyListScope.billingDashboardSection(
    state: BillingUiState,
    onEvent: (BillingUiEvent) -> Unit,
    header: @Composable () -> Unit,
) {
    item(key = "billing-header", contentType = "billing") { header() }
    item(key = "billing-range", contentType = "billing") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = state.range == BillingRange.THIS_MONTH, onClick = { onEvent(BillingUiEvent.SelectRange(BillingRange.THIS_MONTH)) }, label = { Text(stringResource(R.string.billing_range_this_month)) })
            FilterChip(selected = state.range == BillingRange.ALL, onClick = { onEvent(BillingUiEvent.SelectRange(BillingRange.ALL)) }, label = { Text(stringResource(R.string.billing_range_all)) })
        }
    }
    item(key = "billing-summary", contentType = "billing") { SummaryCard(state) }
    if (state.isEmpty) {
        item(key = "billing-empty", contentType = "billing") { EmptyCard() }
    } else {
        item(key = "billing-buckets", contentType = "billing") { BucketCard(state.report) }
        item(key = "billing-sessions-title", contentType = "billing") {
            Text(stringResource(R.string.billing_sessions_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        items(state.report.sessions, key = { "billing-session-${it.sessionId}" }, contentType = { "billing-session" }) { session ->
            SessionCostCard(session)
        }
    }
    item(key = "billing-fx", contentType = "billing") { FxRateCard(state, onEvent) }
    item(key = "billing-preflight-toggle", contentType = "billing") { PreflightToggleCard(state, onEvent) }
}

@Composable
private fun SummaryCard(state: BillingUiState) {
    val report = state.report
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.billing_total_spend), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                if (report.total.estimatedUsd > 0.0) "$" + formatUsd(report.total.estimatedUsd) else stringResource(R.string.preflight_free),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(stringResource(R.string.billing_total_cny, formatCny(report.total.estimatedCny)), style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            MetricLine(stringResource(R.string.billing_calls, report.total.callCount))
            if (report.total.audioSeconds > 0.0) {
                MetricLine(stringResource(R.string.billing_audio, formatSeconds(report.total.audioSeconds)))
            }
            MetricLine(stringResource(R.string.billing_tokens, formatTokenCount(report.total.promptTokens), formatTokenCount(report.total.completionTokens)))
        }
    }
}

@Composable
private fun BucketCard(report: CostLedgerReport) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BucketRow(stringResource(R.string.billing_bucket_asr), report.asr, audioSeconds = report.asr.audioSeconds)
            BucketRow(stringResource(R.string.billing_bucket_vision), report.vision, tokens = report.vision.promptTokens + report.vision.completionTokens)
            BucketRow(stringResource(R.string.billing_bucket_llm), report.llm, tokens = report.llm.promptTokens + report.llm.completionTokens)
        }
    }
}

@Composable
private fun BucketRow(label: String, bucket: CostBucket, audioSeconds: Double = 0.0, tokens: Long = 0L) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            val detail = buildList {
                if (audioSeconds > 0.0) add(stringResource(R.string.billing_bucket_audio_seconds, formatSeconds(audioSeconds)))
                if (tokens > 0L) add(stringResource(R.string.billing_bucket_tokens, formatTokenCount(tokens)))
                add(stringResource(R.string.billing_bucket_calls, bucket.callCount))
            }.joinToString(" · ")
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            if (bucket.estimatedUsd > 0.0) "$" + formatUsd(bucket.estimatedUsd) else stringResource(R.string.preflight_free),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SessionCostCard(session: SessionCostBreakdown) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(session.sessionTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
                Text(
                    if (session.totalUsd > 0.0) "$" + formatUsd(session.totalUsd) else stringResource(R.string.preflight_free),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                stringResource(
                    R.string.billing_session_stage_split,
                    formatUsd(session.vision.estimatedUsd),
                    formatUsd(session.asr.estimatedUsd),
                    formatUsd(session.llm.estimatedUsd),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.billing_session_calls, session.callCount), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EmptyCard() {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.billing_empty_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.billing_empty_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FxRateCard(state: BillingUiState, onEvent: (BillingUiEvent) -> Unit) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.billing_fx_rate_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.billing_fx_rate_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // `null` = untouched, so the field shows the persisted rate; an empty draft stays empty.
            val draft = state.rateDraft
            val fieldValue = draft ?: formatRate(state.usdToCnyRate)
            val draftIsValid = draft?.trim()?.toDoubleOrNull()?.let { it.isFinite() && it > 0.0 } == true
            val showInvalid = draft != null && !draftIsValid
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = fieldValue,
                    onValueChange = { onEvent(BillingUiEvent.UpdateRate(it)) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text("USD → CNY") },
                    isError = showInvalid,
                )
                Button(onClick = { onEvent(BillingUiEvent.SaveRate) }, enabled = draft != null && draftIsValid) {
                    Text(stringResource(R.string.billing_fx_rate_save))
                }
            }
            if (showInvalid) {
                Text(stringResource(R.string.billing_fx_rate_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun PreflightToggleCard(state: BillingUiState, onEvent: (BillingUiEvent) -> Unit) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.billing_preflight_toggle), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.billing_preflight_toggle_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // The switch shows "confirmation enabled", i.e. the inverse of skipPreFlightCostCheck.
            Switch(checked = !state.skipPreFlightCostCheck, onCheckedChange = { onEvent(BillingUiEvent.SetSkipPreFlightCostCheck(!it)) })
        }
    }
}

@Composable
private fun MetricLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

internal fun formatTokenCount(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> String.format(java.util.Locale.US, "%.1fk", tokens / 1_000.0)
    else -> tokens.toString()
}

internal fun formatRate(rate: Double): String =
    if (rate == rate.toLong().toDouble()) rate.toLong().toString() else rate.toString()
