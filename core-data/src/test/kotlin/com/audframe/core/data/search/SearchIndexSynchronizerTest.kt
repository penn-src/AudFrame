package com.audframe.core.data.search

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SearchIndexSynchronizerTest {
    private lateinit var database: AudFrameDatabase
    private lateinit var synchronizer: SearchIndexSynchronizer

    @Before
    fun setUp() = runBlocking {
        database = AudFrameDatabase.createInMemory()
        synchronizer = SearchIndexSynchronizer(database)
        database.sessionDao().upsert(
            RecordingSession("session-search", "", "tutoring", createdAtEpochMs = 1).toEntity(),
        )
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun allFiveSourceTypesAreIndexedAndSearchable() = runBlocking {
        synchronizer.indexSessionTitle("session-search", "高数微积分辅导")
        synchronizer.indexTranscriptSegments(
            "session-search",
            listOf(segment("segment-1", "老师讲解错题解析与公式推导")),
        )
        synchronizer.indexMediaAnchor(
            MediaAnchor(
                id = "anchor-1",
                sessionId = "session-search",
                type = AnchorType.PHOTO,
                offsetMs = 15_000,
                tag = "错题",
                userNote = "错题解析",
                visionResult = VisionAnalysisResult(
                    summary = "拉格朗日中值定理",
                    extractedMarkdown = "\$\$f(x)=x^2\$\$",
                    extractedTerms = listOf("微积分", "公式"),
                    errorDiagnosis = "导数符号错误",
                ),
            ),
        )
        synchronizer.indexNoteDocument(
            NoteDocument("note-1", "session-search", "tutoring", "fixture", 2, "复习提纲", "本节错题总结"),
        )

        assertContains("微积分", SearchSourceType.TITLE)
        assertContains("公式推导", SearchSourceType.TRANSCRIPT)
        assertContains("拉格朗日中值定理", SearchSourceType.VISION)
        assertContains("复习提纲", SearchSourceType.NOTE)
        assertContains("错题解析", SearchSourceType.ANCHOR_NOTE)
    }

    @Test
    fun threeOrMoreChineseCharactersUseTrigramAndOneOrTwoCharactersUseLikeFallback() = runBlocking {
        synchronizer.indexSessionTitle("session-search", "微积分复习")
        synchronizer.indexTranscriptSegments("session-search", listOf(segment("s1", "公式推导之后复习导数")))
        synchronizer.indexMediaAnchor(
            MediaAnchor("a1", "session-search", AnchorType.BOOKMARK, 2_000, tag = "错题解析"),
        )

        assertEquals(SearchSourceType.TITLE, synchronizer.search("微积分").single().sourceType)
        assertEquals(SearchSourceType.TRANSCRIPT, synchronizer.search("公式").single().sourceType)
        assertEquals(SearchSourceType.ANCHOR_NOTE, synchronizer.search("错题").single().sourceType)
        assertTrue(synchronizer.search("导").any { it.sourceType == SearchSourceType.TRANSCRIPT })
        assertTrue(synchronizer.search("拉格朗日中值定理").isEmpty())
    }

    @Test
    fun punctuationQueriesAreBoundAndLikeWildcardsAreEscapedLiterally() = runBlocking {
        val content = "literal quote \" percent %_ underscore _ star * colon : dash - slash \\"
        synchronizer.indexTranscriptSegments(
            "session-search",
            listOf(segment("special", content), segment("plain", "ordinary text without symbols")),
        )

        for (query in listOf("\"", "%", "_", "*", ":", "-", "\\")) {
            val hits = synchronizer.search(query)
            assertTrue("Expected literal punctuation $query", hits.any { it.targetId == "special" })
            assertFalse("Wildcard query $query matched plain row", hits.any { it.targetId == "plain" })
        }
        assertTrue(synchronizer.search("quote \" percent").any { it.targetId == "special" })
        assertTrue(synchronizer.search("%_").any { it.targetId == "special" })
        assertTrue(synchronizer.search("not present").isEmpty())
        assertTrue(synchronizer.search("   ").isEmpty())
    }

    @Test
    fun titleAndSingleSegmentUpdatesReplaceOldRowsWithoutDuplicates() = runBlocking {
        synchronizer.indexSessionTitle("session-search", "旧标题")
        synchronizer.indexSessionTitle("session-search", "新标题")
        assertTrue(synchronizer.search("旧标题").isEmpty())
        assertEquals(1, synchronizer.search("新标题").size)

        synchronizer.upsertTranscriptSegment(segment("editable", "初始错字"))
        synchronizer.upsertTranscriptSegment(segment("editable", "修正后的正文"))
        assertTrue(synchronizer.search("初始错字").isEmpty())
        assertEquals(1, synchronizer.search("修正后的正文").size)
        synchronizer.upsertTranscriptSegment(segment("editable", " "))
        assertTrue(synchronizer.search("修正后的正文").isEmpty())
    }

    @Test
    fun deletingSessionRemovesSearchRows() = runBlocking {
        synchronizer.indexSessionTitle("session-search", "可删除的索引")
        synchronizer.indexTranscriptSegments("session-search", listOf(segment("s1", "可删除的逐字稿")))

        database.sessionDao().deleteById("session-search")

        assertTrue(synchronizer.search("可删除").isEmpty())
    }

    private suspend fun assertContains(query: String, sourceType: SearchSourceType) {
        assertTrue("Missing $sourceType result for $query", synchronizer.search(query).any { it.sourceType == sourceType })
    }

    private fun segment(id: String, text: String) = TranscriptSegment(
        id = id,
        sessionId = "session-search",
        chunkId = "chunk-$id",
        startSessionMs = 10_000,
        endSessionMs = 12_000,
        text = text,
    )
}
