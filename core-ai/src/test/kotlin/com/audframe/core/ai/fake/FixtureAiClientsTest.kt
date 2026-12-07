package com.audframe.core.ai.fake

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FixtureAiClientsTest {

    @Test
    fun `offline fixture pipeline runs deterministically at zero cost`() = runTest {
        val clients = FixtureAiClients()

        val vision = clients.analyzePhoto("photo_0001.jpg", "tutoring").getOrThrow()
        assertTrue(vision.result.extractedTerms.contains("泰勒展开"))

        val asr = clients.transcribe("chunk_0000.m4a", prompt = "关键词: 泰勒展开").getOrThrow()
        assertTrue(asr.hasWordOrSegmentTimestamps)
        assertTrue(asr.segments.isNotEmpty())

        val summary = clients.complete("system", "user").getOrThrow()
        assertTrue(summary.content.contains("audframe://seek?ms="))
    }
}
