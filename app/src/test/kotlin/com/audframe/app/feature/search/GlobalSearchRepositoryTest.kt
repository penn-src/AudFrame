package com.audframe.app.feature.search

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.domain.model.*
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GlobalSearchRepositoryTest {
    private lateinit var database: AudFrameDatabase
    private lateinit var synchronizer: SearchIndexSynchronizer
    private lateinit var repository: GlobalSearchRepository

    @Before fun setUp() = runTest {
        database = AudFrameDatabase.createInMemory()
        synchronizer = SearchIndexSynchronizer(database)
        repository = GlobalSearchRepository(database, synchronizer)
        val session = RecordingSession("s1", "微积分错题课堂", "tutoring", createdAtEpochMs = 1, totalDurationMs = 60_000)
        database.sessionDao().insert(session.toEntity())
        synchronizer.indexSessionTitle(session.id, session.title)
        val segment = TranscriptSegment("seg", "s1", "c1", 12_000, 20_000, text = "导数与微积分的泰勒展开")
        synchronizer.indexTranscriptSegments("s1", listOf(segment))
        val photo = MediaAnchor("photo", "s1", AnchorType.PHOTO, 8_000, tag = "错题", userNote = "导数易错点",
            visionResult = VisionAnalysisResult("板书", "泰勒展开公式", listOf("微积分")))
        synchronizer.indexMediaAnchor(photo)
        synchronizer.indexNoteDocument(NoteDocument("note", "s1", "tutoring", "fixture", 1, "高数", "微积分重点与错题复盘"))
    }

    @After fun tearDown() { database.close() }

    @Test fun `short Chinese LIKE searches all indexed sources with session metadata`() = runTest {
        val hits = repository.search("错题")
        assertEquals(setOf(SearchSourceType.TITLE, SearchSourceType.NOTE, SearchSourceType.ANCHOR_NOTE), hits.map { it.sourceType }.toSet())
        assertTrue(hits.all { it.sessionTitle == "微积分错题课堂" })
        val one = repository.search("导")
        assertEquals(setOf(SearchSourceType.TRANSCRIPT, SearchSourceType.ANCHOR_NOTE), one.map { it.sourceType }.toSet())
        assertEquals(12_000, one.single { it.sourceType == SearchSourceType.TRANSCRIPT }.offsetMs)
    }

    @Test fun `trigram queries hit title transcript vision and note and preserve offsets`() = runTest {
        val hits = repository.search("微积分")
        assertEquals(setOf(SearchSourceType.TITLE, SearchSourceType.TRANSCRIPT, SearchSourceType.VISION, SearchSourceType.NOTE), hits.map { it.sourceType }.toSet())
        val photo = repository.search("泰勒展开").single { it.sourceType == SearchSourceType.VISION }
        assertEquals(8_000, photo.offsetMs)
        assertEquals("photo", photo.targetId)
    }

    @Test fun `orphan search hits are filtered rather than navigable`() = runTest {
        database.sessionDao().deleteById("s1")
        // Existing trigger deletes rows; explicit empty assertion also guards repository filtering.
        assertTrue(repository.search("微积分").isEmpty())
    }
}
