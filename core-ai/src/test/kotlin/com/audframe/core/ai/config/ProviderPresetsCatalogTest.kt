package com.audframe.core.ai.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPresetsCatalogTest {

    @Test
    fun `legacy provider ids remain intact in ProviderPresets all`() {
        val ids = ProviderPresets.all.map { it.providerId }.toSet()
        val requiredLegacy = setOf(
            "openai",
            "openai_whisper",
            "groq",
            "openrouter",
            "deepseek",
            "siliconflow",
            "gemini_compat",
            "custom",
        )
        assertTrue(ids.containsAll(requiredLegacy))
        assertTrue(ids.containsAll(setOf("kimi", "glm", "aihubmix")))
    }

    @Test
    fun `catalog returns exact fixed priority ordering`() {
        val ids = ProviderPresets.catalog().map { it.catalogId }
        assertEquals(
            listOf("deepseek", "kimi", "glm", "openai", "gemini_compat"),
            ids.take(5),
        )
        assertEquals(
            listOf(
                "deepseek",
                "kimi",
                "glm",
                "openai",
                "gemini_compat",
                "siliconflow",
                "aihubmix",
                "openrouter",
                "groq",
                "custom",
            ),
            ids,
        )
    }

    @Test
    fun `provider presets provide official base urls and role metadata without hardcoded models`() {
        ProviderPresets.all.forEach { preset ->
            assertEquals("Preset ${preset.providerId} must not hardcode a model", "", preset.model)
        }
        ProviderPresets.catalog().forEach { entry ->
            entry.roleConfigs.forEach { (role, config) ->
                assertEquals("Catalog ${entry.catalogId}/${role.name} must not hardcode a model", "", config.model)
            }
        }

        val kimi = ProviderPresets.catalogEntry("kimi")
        assertNotNull(kimi)
        assertEquals("https://api.moonshot.cn/v1", kimi!!.baseUrl)
        assertEquals(listOf(EndpointRole.VISION, EndpointRole.LLM), kimi.supportedRoles)
        assertEquals("", kimi.configFor(EndpointRole.LLM)?.model)
        assertEquals(128_000, kimi.configFor(EndpointRole.LLM)?.maxContextTokens)
        assertEquals("", kimi.configFor(EndpointRole.VISION)?.model)
        assertEquals(32_768, kimi.configFor(EndpointRole.VISION)?.maxContextTokens)

        val glm = ProviderPresets.catalogEntry("glm")
        assertNotNull(glm)
        assertEquals("https://open.bigmodel.cn/api/paas/v4", glm!!.baseUrl)
        assertEquals(listOf(EndpointRole.VISION, EndpointRole.LLM), glm.supportedRoles)
        assertEquals("", glm.configFor(EndpointRole.LLM)?.model)
        assertEquals(128_000, glm.configFor(EndpointRole.LLM)?.maxContextTokens)
        assertEquals("", glm.configFor(EndpointRole.VISION)?.model)
        assertEquals(32_768, glm.configFor(EndpointRole.VISION)?.maxContextTokens)

        val aihubmix = ProviderPresets.catalogEntry("aihubmix")
        assertNotNull(aihubmix)
        assertEquals("https://aihubmix.com/v1", aihubmix!!.baseUrl)
        assertEquals(listOf(EndpointRole.ASR, EndpointRole.VISION, EndpointRole.LLM), aihubmix.supportedRoles)
        assertEquals("", aihubmix.configFor(EndpointRole.ASR)?.model)
        assertEquals("", aihubmix.configFor(EndpointRole.VISION)?.model)
        assertEquals("", aihubmix.configFor(EndpointRole.LLM)?.model)
        assertEquals(128_000, aihubmix.configFor(EndpointRole.LLM)?.maxContextTokens)
    }

    @Test
    fun `recommendedFor preserves catalog relative ordering for every role`() {
        assertEquals(
            listOf("openai_whisper", "siliconflow", "aihubmix", "groq", "custom"),
            ProviderPresets.recommendedFor(EndpointRole.ASR).map { it.providerId },
        )
        assertEquals(
            listOf("kimi", "glm", "openai", "gemini_compat", "siliconflow", "aihubmix", "openrouter", "custom"),
            ProviderPresets.recommendedFor(EndpointRole.VISION).map { it.providerId },
        )
        assertEquals(
            listOf(
                "deepseek",
                "kimi",
                "glm",
                "openai",
                "gemini_compat",
                "siliconflow",
                "aihubmix",
                "openrouter",
                "groq",
                "custom",
            ),
            ProviderPresets.recommendedFor(EndpointRole.LLM).map { it.providerId },
        )
    }

    @Test
    fun `unsupported role fallback populates baseUrl with empty model safely`() {
        val deepseek = ProviderPresets.catalogEntry("deepseek")!!
        assertFalse(deepseek.supports(EndpointRole.ASR))
        val fallback = deepseek.configForOrFallback(EndpointRole.ASR)
        assertEquals("deepseek", fallback.providerId)
        assertEquals("https://api.deepseek.com/v1", fallback.baseUrl)
        assertEquals("", fallback.model)
    }

    @Test
    fun `resolveCatalogEntry maps legacy ids and matching base urls`() {
        assertEquals("openai", ProviderPresets.catalogEntry("openai_whisper")?.catalogId)
        assertEquals(
            "openai",
            ProviderPresets.resolveCatalogEntry("openai_whisper", "https://api.openai.com/v1/").catalogId,
        )
        assertEquals(
            "glm",
            ProviderPresets.resolveCatalogEntry("custom", "https://open.bigmodel.cn/api/paas/v4/").catalogId,
        )
        assertEquals(
            "custom",
            ProviderPresets.resolveCatalogEntry("openai", "https://my-local-gateway.internal/v1").catalogId,
        )
    }
}
