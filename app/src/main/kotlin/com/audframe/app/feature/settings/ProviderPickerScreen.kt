package com.audframe.app.feature.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.ProviderCatalogEntry
import com.audframe.core.ai.config.ProviderPresets

internal data class ProviderBrandVisual(
    @StringRes val nameRes: Int,
    @StringRes val descriptionRes: Int,
    @StringRes val highlightRes: Int,
    @DrawableRes val logoRes: Int? = null,
    val tintableMonoLogo: Boolean = false,
    val monoTintOverride: Color? = null,
    val icon: ImageVector? = null,
)

internal enum class ProviderStatusBadge {
    CURRENT,
    ENABLED,
    PRESET,
}

internal fun providerBrandVisual(catalogId: String): ProviderBrandVisual = when (catalogId) {
    "deepseek" -> ProviderBrandVisual(
        nameRes = R.string.provider_deepseek,
        descriptionRes = R.string.provider_desc_deepseek,
        highlightRes = R.string.provider_highlight_deepseek,
        logoRes = R.drawable.ic_provider_deepseek,
        tintableMonoLogo = false,
    )
    "kimi" -> ProviderBrandVisual(
        nameRes = R.string.provider_kimi,
        descriptionRes = R.string.provider_desc_kimi,
        highlightRes = R.string.provider_highlight_kimi,
        logoRes = R.drawable.ic_provider_kimi,
        tintableMonoLogo = true,
        monoTintOverride = null,
    )
    "glm" -> ProviderBrandVisual(
        nameRes = R.string.provider_glm,
        descriptionRes = R.string.provider_desc_glm,
        highlightRes = R.string.provider_highlight_glm,
        logoRes = R.drawable.ic_provider_glm,
        tintableMonoLogo = false,
    )
    "openai" -> ProviderBrandVisual(
        nameRes = R.string.provider_openai,
        descriptionRes = R.string.provider_desc_openai,
        highlightRes = R.string.provider_highlight_openai,
        logoRes = R.drawable.ic_provider_openai,
        tintableMonoLogo = true,
        monoTintOverride = null,
    )
    "gemini_compat" -> ProviderBrandVisual(
        nameRes = R.string.provider_gemini,
        descriptionRes = R.string.provider_desc_gemini,
        highlightRes = R.string.provider_highlight_gemini,
        logoRes = R.drawable.ic_provider_gemini,
        tintableMonoLogo = false,
    )
    "siliconflow" -> ProviderBrandVisual(
        nameRes = R.string.provider_siliconflow,
        descriptionRes = R.string.provider_desc_siliconflow,
        highlightRes = R.string.provider_highlight_siliconflow,
        logoRes = R.drawable.ic_provider_siliconflow,
        tintableMonoLogo = false,
    )
    "aihubmix" -> ProviderBrandVisual(
        nameRes = R.string.provider_aihubmix,
        descriptionRes = R.string.provider_desc_aihubmix,
        highlightRes = R.string.provider_highlight_aihubmix,
        logoRes = R.drawable.ic_provider_aihubmix,
        tintableMonoLogo = false,
    )
    "openrouter" -> ProviderBrandVisual(
        nameRes = R.string.provider_openrouter,
        descriptionRes = R.string.provider_desc_openrouter,
        highlightRes = R.string.provider_highlight_openrouter,
        logoRes = R.drawable.ic_provider_openrouter,
        tintableMonoLogo = true,
        monoTintOverride = null,
    )
    "groq" -> ProviderBrandVisual(
        nameRes = R.string.provider_groq,
        descriptionRes = R.string.provider_desc_groq,
        highlightRes = R.string.provider_highlight_groq,
        logoRes = R.drawable.ic_provider_groq,
        tintableMonoLogo = true,
        monoTintOverride = Color(0xFFF55036),
    )
    else -> ProviderBrandVisual(
        nameRes = R.string.provider_custom,
        descriptionRes = R.string.provider_desc_custom,
        highlightRes = R.string.provider_highlight_custom,
        icon = Icons.Rounded.Tune,
    )
}

internal fun resolveProviderStatusBadge(
    entry: ProviderCatalogEntry,
    selectedRole: EndpointRole,
    endpoints: Map<EndpointRole, ByokEndpointState>,
): ProviderStatusBadge {
    val currentEndpoint = endpoints[selectedRole]
    if (currentEndpoint != null) {
        val activeForCurrent = ProviderPresets.resolveCatalogEntry(
            currentEndpoint.settings.providerId,
            currentEndpoint.settings.baseUrl,
        )
        if (activeForCurrent.catalogId == entry.catalogId) {
            return ProviderStatusBadge.CURRENT
        }
    }
    val enabledElsewhere = EndpointRole.entries.any { role ->
        val endpoint = endpoints[role] ?: return@any false
        val matched = ProviderPresets.resolveCatalogEntry(endpoint.settings.providerId, endpoint.settings.baseUrl)
        matched.catalogId == entry.catalogId && endpoint.hasApiKey
    }
    return if (enabledElsewhere) ProviderStatusBadge.ENABLED else ProviderStatusBadge.PRESET
}

/**
 * Pure filter helper keeping the catalog's exact relative priority order intact.
 */
internal fun filterProviderCatalog(
    catalog: List<ProviderCatalogEntry>,
    query: String,
    selectedRole: EndpointRole,
    onlyRecommendedForRole: Boolean,
    localizedTextProvider: (ProviderCatalogEntry) -> List<String> = { emptyList() },
): List<ProviderCatalogEntry> {
    val scoped = if (onlyRecommendedForRole) {
        catalog.filter { it.supports(selectedRole) }
    } else {
        catalog
    }
    val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return scoped
    return scoped.filter { entry ->
        val searchable = buildList {
            add(entry.catalogId)
            add(entry.displayName)
            add(entry.baseUrl)
            addAll(entry.aliases)
            addAll(localizedTextProvider(entry))
            entry.supportedRoles.forEach { role ->
                add(role.name)
                when (role) {
                    EndpointRole.ASR -> add("语音转写")
                    EndpointRole.VISION -> add("视觉解析")
                    EndpointRole.LLM -> add("总结问答")
                }
            }
            entry.roleConfigs.values.forEach { config ->
                add(config.providerId)
                add(config.model)
            }
        }.joinToString(" ").lowercase()
        tokens.all { token -> searchable.contains(token) }
    }
}

internal fun formatSupportedRolesSummary(roles: List<EndpointRole>): String =
    roles.joinToString(" · ") { role ->
        when (role) {
            EndpointRole.ASR -> "ASR"
            EndpointRole.VISION -> "Vision"
            EndpointRole.LLM -> "LLM"
        }
    }

internal fun formatContextWindow(tokens: Int): String = when {
    tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
    tokens >= 1_000 -> "${tokens / 1_000}K"
    else -> tokens.toString()
}

@Composable
internal fun ProviderBrandBadge(
    catalogId: String,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val visual = remember(catalogId) { providerBrandVisual(catalogId) }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val logoRes = visual.logoRes
        val icon = visual.icon
        when {
            logoRes != null && visual.tintableMonoLogo -> {
                Icon(
                    painter = painterResource(logoRes),
                    contentDescription = null,
                    tint = visual.monoTintOverride ?: MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(size * 0.58f),
                )
            }
            logoRes != null -> {
                Image(
                    painter = painterResource(logoRes),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(size * 0.64f),
                )
            }
            icon != null -> {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size * 0.52f),
                )
            }
        }
    }
}

@Composable
internal fun ProviderPickerSubPage(
    state: SettingsUiState,
    contentPadding: PaddingValues,
    onApplyToCurrentRole: (String) -> Unit,
    onApplyToAllCompatibleRoles: (String) -> Unit,
) {
    val catalog = remember { ProviderPresets.catalog() }
    var query by rememberSaveable { mutableStateOf("") }
    var onlyRecommended by rememberSaveable { mutableStateOf(false) }
    var defaultsDialogEntry by remember { mutableStateOf<ProviderCatalogEntry?>(null) }

    val localizedSearchMeta = catalog.associate { entry ->
        val visual = providerBrandVisual(entry.catalogId)
        entry.catalogId to listOf(
            stringResource(visual.nameRes),
            stringResource(visual.descriptionRes),
            stringResource(visual.highlightRes),
        )
    }

    val effectiveRole = if (state.useUnifiedConfig) EndpointRole.LLM else state.selectedRole
    val effectiveOnlyRecommended = if (state.useUnifiedConfig) false else onlyRecommended

    val filteredCatalog = remember(catalog, query, effectiveRole, effectiveOnlyRecommended, localizedSearchMeta) {
        filterProviderCatalog(
            catalog = catalog,
            query = query,
            selectedRole = effectiveRole,
            onlyRecommendedForRole = effectiveOnlyRecommended,
            localizedTextProvider = { localizedSearchMeta[it.catalogId].orEmpty() },
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "provider-search-capsule") {
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
            ) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.provider_picker_clear_search),
                                )
                            }
                        }
                    },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.provider_picker_search_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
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

        if (!state.useUnifiedConfig) {
            item(key = "provider-scope-chips") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = !onlyRecommended,
                        onClick = { onlyRecommended = false },
                        label = { Text(stringResource(R.string.provider_picker_filter_all)) },
                    )
                    FilterChip(
                        selected = onlyRecommended,
                        onClick = { onlyRecommended = true },
                        label = { Text(stringResource(R.string.provider_picker_filter_recommended)) },
                    )
                }
            }
        }

        if (filteredCatalog.isEmpty()) {
            item(key = "provider-empty") {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.provider_picker_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedButton(
                            onClick = {
                                query = ""
                                onlyRecommended = false
                            },
                        ) {
                            Text(stringResource(R.string.provider_picker_empty_reset))
                        }
                    }
                }
            }
        } else {
            items(filteredCatalog, key = { it.catalogId }) { entry ->
                val statusBadge = resolveProviderStatusBadge(
                    entry = entry,
                    selectedRole = effectiveRole,
                    endpoints = state.endpoints,
                )
                ProviderCatalogCard(
                    entry = entry,
                    selectedRole = effectiveRole,
                    useUnifiedConfig = state.useUnifiedConfig,
                    statusBadge = statusBadge,
                    onClickCard = { onApplyToCurrentRole(entry.catalogId) },
                    onApplyCurrent = { onApplyToCurrentRole(entry.catalogId) },
                    onApplyAllCompatible = { onApplyToAllCompatibleRoles(entry.catalogId) },
                    onViewDefaults = { defaultsDialogEntry = entry },
                )
            }
        }
    }

    defaultsDialogEntry?.let { entry ->
        ProviderDefaultsDialog(
            entry = entry,
            onDismiss = { defaultsDialogEntry = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCatalogCard(
    entry: ProviderCatalogEntry,
    selectedRole: EndpointRole,
    useUnifiedConfig: Boolean,
    statusBadge: ProviderStatusBadge,
    onClickCard: () -> Unit,
    onApplyCurrent: () -> Unit,
    onApplyAllCompatible: () -> Unit,
    onViewDefaults: () -> Unit,
) {
    val visual = remember(entry.catalogId) { providerBrandVisual(entry.catalogId) }
    val extendedColors = LocalAudFrameExtendedColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val statusTextRes = when (statusBadge) {
        ProviderStatusBadge.CURRENT -> R.string.provider_status_current
        ProviderStatusBadge.ENABLED -> R.string.provider_status_enabled
        ProviderStatusBadge.PRESET -> R.string.provider_status_preset
    }
    val statusBg = when (statusBadge) {
        ProviderStatusBadge.CURRENT, ProviderStatusBadge.ENABLED ->
            extendedColors.vadSpeechGreen.copy(alpha = 0.16f)
        ProviderStatusBadge.PRESET ->
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val statusFg = when (statusBadge) {
        ProviderStatusBadge.CURRENT, ProviderStatusBadge.ENABLED ->
            extendedColors.vadSpeechGreen
        ProviderStatusBadge.PRESET ->
            MaterialTheme.colorScheme.onSurfaceVariant
    }

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClickCard,
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProviderBrandBadge(
                catalogId = entry.catalogId,
                size = 44.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(visual.nameRes),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.baseUrl.ifBlank { stringResource(R.string.provider_card_custom_url_hint) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProviderMetaPill(
                        text = stringResource(statusTextRes),
                        containerColor = statusBg,
                        contentColor = statusFg,
                    )
                    ProviderMetaPill(
                        text = formatSupportedRolesSummary(entry.supportedRoles),
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.provider_more_actions),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (useUnifiedConfig) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.provider_menu_apply_unified)) },
                            leadingIcon = { Icon(Icons.Rounded.TaskAlt, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onApplyCurrent()
                            },
                        )
                    } else {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        R.string.provider_menu_apply_current,
                                        stringResource(selectedRole.labelRes()),
                                    ),
                                )
                            },
                            leadingIcon = { Icon(Icons.Rounded.TaskAlt, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onApplyCurrent()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.provider_menu_apply_all)) },
                            leadingIcon = { Icon(Icons.Rounded.DoneAll, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onApplyAllCompatible()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.provider_menu_view_defaults)) },
                        leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onViewDefaults()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderMetaPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ProviderDefaultsDialog(
    entry: ProviderCatalogEntry,
    onDismiss: () -> Unit,
) {
    val visual = remember(entry.catalogId) { providerBrandVisual(entry.catalogId) }
    val providerName = stringResource(visual.nameRes)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProviderBrandBadge(catalogId = entry.catalogId, size = 32.dp)
                Text(
                    text = stringResource(R.string.provider_defaults_dialog_title, providerName),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (entry.catalogId == "custom") {
                    Text(
                        text = stringResource(R.string.provider_defaults_custom_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.provider_defaults_base_url),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = entry.baseUrl,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        entry.supportedRoles.forEach { role ->
                            val config = entry.configFor(role) ?: return@forEach
                            val roleLabel = stringResource(role.labelRes())
                            val line = if (role == EndpointRole.ASR) {
                                stringResource(R.string.provider_defaults_role_capability_only, roleLabel)
                            } else {
                                stringResource(
                                    R.string.provider_defaults_role_capability_ctx,
                                    roleLabel,
                                    formatContextWindow(config.maxContextTokens),
                                )
                            }
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.provider_defaults_fetch_models_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.provider_defaults_close))
            }
        },
    )
}
