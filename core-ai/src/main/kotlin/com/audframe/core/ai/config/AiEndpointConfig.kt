package com.audframe.core.ai.config

import kotlinx.serialization.Serializable

@Serializable
enum class AiMode {
    OFFLINE_FIXTURE,
    LIVE_BYOK,
}

@Serializable
data class ModelPricing(
    val inputUsdPerMillionTokens: Double = 0.0,
    val outputUsdPerMillionTokens: Double = 0.0,
    val audioUsdPerMinute: Double = 0.0,
)

@Serializable
data class AiEndpointConfig(
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val model: String,
    val maxContextTokens: Int = 128_000,
    val supportsVerboseTimestamps: Boolean = true,
    val pricing: ModelPricing = ModelPricing(),
)

/**
 * Aggregated multi-role catalog entry representing one provider brand across ASR / Vision / LLM.
 */
data class ProviderCatalogEntry(
    val catalogId: String,
    val displayName: String,
    val baseUrl: String,
    val roleConfigs: Map<EndpointRole, AiEndpointConfig>,
    val aliases: List<String> = emptyList(),
) {
    val supportedRoles: List<EndpointRole>
        get() = EndpointRole.entries.filter { it in roleConfigs }

    fun supports(role: EndpointRole): Boolean = role in roleConfigs

    fun configFor(role: EndpointRole): AiEndpointConfig? = roleConfigs[role]

    /**
     * Returns the native preset for [role], or a safe fallback pre-filled with this provider's
     * [baseUrl] so the user can enter a custom model name without crashing.
     */
    fun configForOrFallback(role: EndpointRole): AiEndpointConfig =
        roleConfigs[role] ?: AiEndpointConfig(
            providerId = catalogId,
            displayName = displayName,
            baseUrl = baseUrl,
            model = "",
            maxContextTokens = roleConfigs.values.firstOrNull()?.maxContextTokens ?: 128_000,
        )
}

/**
 * Built-in OpenAI-compatible provider presets. Users supply their own API keys via BYOK and fetch
 * live model IDs from `GET /models` or add custom model IDs instead of relying on hardcoded defaults.
 */
object ProviderPresets {
    val all: List<AiEndpointConfig> = listOf(
        AiEndpointConfig(
            providerId = "openai",
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            model = "",
            maxContextTokens = 128_000,
        ),
        AiEndpointConfig(
            providerId = "openai_whisper",
            displayName = "OpenAI Whisper",
            baseUrl = "https://api.openai.com/v1",
            model = "",
            supportsVerboseTimestamps = true,
        ),
        AiEndpointConfig(
            providerId = "groq",
            displayName = "Groq",
            baseUrl = "https://api.groq.com/openai/v1",
            model = "",
            supportsVerboseTimestamps = true,
        ),
        AiEndpointConfig(
            providerId = "openrouter",
            displayName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "",
            maxContextTokens = 128_000,
        ),
        AiEndpointConfig(
            providerId = "deepseek",
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            model = "",
            maxContextTokens = 64_000,
        ),
        AiEndpointConfig(
            providerId = "kimi",
            displayName = "Kimi (月之暗面)",
            baseUrl = "https://api.moonshot.cn/v1",
            model = "",
            maxContextTokens = 128_000,
        ),
        AiEndpointConfig(
            providerId = "glm",
            displayName = "GLM (智谱 AI)",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            model = "",
            maxContextTokens = 128_000,
        ),
        AiEndpointConfig(
            providerId = "siliconflow",
            displayName = "SiliconFlow (硅基流动)",
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "",
            maxContextTokens = 32_768,
        ),
        AiEndpointConfig(
            providerId = "aihubmix",
            displayName = "AiHubMix",
            baseUrl = "https://aihubmix.com/v1",
            model = "",
            maxContextTokens = 128_000,
        ),
        AiEndpointConfig(
            providerId = "gemini_compat",
            displayName = "Google Gemini (OpenAI Compat)",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            model = "",
            maxContextTokens = 1_000_000,
        ),
        AiEndpointConfig(
            providerId = "custom",
            displayName = "Custom OpenAI-Compatible",
            baseUrl = "",
            model = "",
            maxContextTokens = 128_000,
        ),
    )

    private val catalogEntries: List<ProviderCatalogEntry> by lazy {
        val byId = all.associateBy { it.providerId }
        val deepseek = byId.getValue("deepseek")
        val kimi = byId.getValue("kimi")
        val glm = byId.getValue("glm")
        val openai = byId.getValue("openai")
        val openaiWhisper = byId.getValue("openai_whisper")
        val gemini = byId.getValue("gemini_compat")
        val siliconflow = byId.getValue("siliconflow")
        val aihubmix = byId.getValue("aihubmix")
        val openrouter = byId.getValue("openrouter")
        val groq = byId.getValue("groq")
        val custom = byId.getValue("custom")

        listOf(
            ProviderCatalogEntry(
                catalogId = "deepseek",
                displayName = "DeepSeek",
                baseUrl = deepseek.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.LLM to deepseek,
                ),
                aliases = listOf("deepseek", "深度求索"),
            ),
            ProviderCatalogEntry(
                catalogId = "kimi",
                displayName = "Kimi (月之暗面)",
                baseUrl = kimi.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.VISION to kimi.copy(maxContextTokens = 32_768),
                    EndpointRole.LLM to kimi.copy(maxContextTokens = 128_000),
                ),
                aliases = listOf("kimi", "moonshot", "月之暗面"),
            ),
            ProviderCatalogEntry(
                catalogId = "glm",
                displayName = "GLM (智谱 AI)",
                baseUrl = glm.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.VISION to glm.copy(maxContextTokens = 32_768),
                    EndpointRole.LLM to glm.copy(maxContextTokens = 128_000),
                ),
                aliases = listOf("glm", "zhipu", "bigmodel", "智谱", "智谱AI"),
            ),
            ProviderCatalogEntry(
                catalogId = "openai",
                displayName = "OpenAI",
                baseUrl = openai.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.ASR to openaiWhisper.copy(displayName = "OpenAI"),
                    EndpointRole.VISION to openai,
                    EndpointRole.LLM to openai,
                ),
                aliases = listOf("openai", "openai_whisper", "gpt", "whisper", "chatgpt"),
            ),
            ProviderCatalogEntry(
                catalogId = "gemini_compat",
                displayName = "Gemini",
                baseUrl = gemini.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.VISION to gemini,
                    EndpointRole.LLM to gemini,
                ),
                aliases = listOf("gemini", "google", "gemini_compat", "谷歌"),
            ),
            ProviderCatalogEntry(
                catalogId = "siliconflow",
                displayName = "硅基流动 (SiliconFlow)",
                baseUrl = siliconflow.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.ASR to siliconflow,
                    EndpointRole.VISION to siliconflow.copy(maxContextTokens = 32_768),
                    EndpointRole.LLM to siliconflow.copy(maxContextTokens = 32_768),
                ),
                aliases = listOf("siliconflow", "硅基流动", "qwen", "sensevoice"),
            ),
            ProviderCatalogEntry(
                catalogId = "aihubmix",
                displayName = "AiHubMix",
                baseUrl = aihubmix.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.ASR to aihubmix.copy(supportsVerboseTimestamps = true),
                    EndpointRole.VISION to aihubmix.copy(maxContextTokens = 128_000),
                    EndpointRole.LLM to aihubmix.copy(maxContextTokens = 128_000),
                ),
                aliases = listOf("aihubmix", "聚合", "中转"),
            ),
            ProviderCatalogEntry(
                catalogId = "openrouter",
                displayName = "OpenRouter",
                baseUrl = openrouter.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.VISION to openrouter,
                    EndpointRole.LLM to openrouter,
                ),
                aliases = listOf("openrouter", "路由", "聚合"),
            ),
            ProviderCatalogEntry(
                catalogId = "groq",
                displayName = "Groq",
                baseUrl = groq.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.ASR to groq,
                    EndpointRole.LLM to groq.copy(maxContextTokens = 128_000),
                ),
                aliases = listOf("groq", "llama", "whisper"),
            ),
            ProviderCatalogEntry(
                catalogId = "custom",
                displayName = "Custom OpenAI-Compatible",
                baseUrl = custom.baseUrl,
                roleConfigs = mapOf(
                    EndpointRole.ASR to custom,
                    EndpointRole.VISION to custom,
                    EndpointRole.LLM to custom,
                ),
                aliases = listOf("custom", "自定义", "openai", "兼容", "ollama", "vllm"),
            ),
        )
    }

    /**
     * Returns the fixed-order aggregated provider catalog:
     * DeepSeek -> Kimi -> GLM -> OpenAI -> Gemini -> SiliconFlow -> AiHubMix -> OpenRouter -> Groq -> Custom.
     */
    fun catalog(): List<ProviderCatalogEntry> = catalogEntries

    /**
     * Resolves a catalog entry by [catalogId] or any legacy role-specific providerId (e.g. `openai_whisper`).
     */
    fun catalogEntry(idOrProviderId: String): ProviderCatalogEntry? =
        catalogEntries.firstOrNull { entry ->
            entry.catalogId == idOrProviderId || entry.roleConfigs.values.any { it.providerId == idOrProviderId }
        }

    /**
     * Resolves the best matching catalog entry for an endpoint's [providerId] and [baseUrl],
     * falling back to the `custom` catalog entry.
     */
    fun resolveCatalogEntry(providerId: String, baseUrl: String): ProviderCatalogEntry {
        val normalizedUrl = baseUrl.trim().trimEnd('/').lowercase()
        val byId = catalogEntry(providerId)
        if (byId != null && byId.catalogId != "custom") {
            if (normalizedUrl.isBlank() || byId.baseUrl.trimEnd('/').lowercase() == normalizedUrl) {
                return byId
            }
        }
        if (normalizedUrl.isNotBlank()) {
            catalogEntries.firstOrNull { entry ->
                entry.catalogId != "custom" && entry.baseUrl.trimEnd('/').lowercase() == normalizedUrl
            }?.let { return it }
        }
        return catalogEntries.first { it.catalogId == "custom" }
    }
}

/** OpenAI-compatible ASR, image understanding, and summary endpoints are configured independently. */
enum class EndpointRole { ASR, VISION, LLM }

/** Role-specific defaults ordered identically to [ProviderPresets.catalog]. */
fun ProviderPresets.recommendedFor(role: EndpointRole): List<AiEndpointConfig> =
    catalog().mapNotNull { it.configFor(role) }
