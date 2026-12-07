package com.audframe.core.ai.asr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WhisperHallucinationFilterTest {

    @Test
    fun `removes known silence hallucination subtitles`() {
        val cleaned = WhisperHallucinationFilter.clean("请订阅我的频道 Subtitles by the Amara.org community")
        assertEquals("请订阅我的频道", cleaned)
        assertTrue(WhisperHallucinationFilter.clean("字幕由 Amara.org 社区提供").isEmpty())
        assertTrue(WhisperHallucinationFilter.clean("Subscribe and bell it!").isEmpty())
        assertTrue(WhisperHallucinationFilter.clean("Thanks for watching!").isEmpty())
    }

    @Test
    fun `keeps normal speech untouched`() {
        val text = "我们来看这道题的极限定义，注意闭区间连续。"
        assertEquals(text, WhisperHallucinationFilter.clean(text))
    }

    @Test
    fun `compresses a phrase repeated four or more times consecutively into one occurrence`() {
        val cleaned = WhisperHallucinationFilter.clean("谢谢观看 谢谢观看 谢谢观看 谢谢观看 谢谢观看")
        assertEquals("谢谢观看", cleaned)
    }

    @Test
    fun `three consecutive repetitions are preserved`() {
        val text = "好的 好的 好的 我们继续"
        assertEquals(text, WhisperHallucinationFilter.clean(text))
    }

    @Test
    fun `segment list filtering drops segments that become empty`() {
        val result = WhisperHallucinationFilter.filterSegments(
            listOf("我们继续讲极限", "字幕由 Amara.org 社区提供", ""),
        )
        assertEquals(listOf("我们继续讲极限"), result)
    }
}
