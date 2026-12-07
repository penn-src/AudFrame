package com.audframe.app.feature.capture

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.RecordingSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingAnchorRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var database: AudFrameDatabase? = null

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun photosWithinThirtySecondsBackfillFirstAnchorAndShareGroup() = runBlocking {
        val repository = repository()
        val first = repository.savePhotoAnchor(SESSION_ID, 1_000, "photos/first.jpg")
        val second = repository.savePhotoAnchor(SESSION_ID, 31_000, "photos/second.jpg")

        val persistedFirst = database!!.mediaAnchorDao().getById(first.id)

        assertNotNull(persistedFirst?.burstGroupId)
        assertEquals(persistedFirst?.burstGroupId, second.burstGroupId)
        assertEquals(AnchorType.PHOTO, second.type)
    }

    @Test
    fun annotationChangesAreImmediatelySearchableIncludingTwoCharacterChineseQuery() = runBlocking {
        val repository = repository()
        val anchor = repository.createBookmarkAnchor(SESSION_ID, 9_000)

        repository.updateAnchorAnnotation(anchor.id, tag = "错题", userNote = "积分法易错")

        val tagHits = SearchIndexSynchronizer(database!!).search("错题")
        val noteHits = SearchIndexSynchronizer(database!!).search("积分法")
        assertEquals(SearchSourceType.ANCHOR_NOTE, tagHits.single().sourceType)
        assertTrue(noteHits.any { it.targetId == anchor.id })
    }

    @Test
    fun undoRemovesRoomIndexOriginalAndThumbnail() = runBlocking {
        val repository = repository()
        val relativePath = "photos/photo_000010_a1b2.jpg"
        val original = File(layout.photosDir(SESSION_ID), "photo_000010_a1b2.jpg").apply { writeBytes(byteArrayOf(1)) }
        val thumbnail = File(layout.photosDir(SESSION_ID), "photo_000010_a1b2_thumb.jpg").apply { writeBytes(byteArrayOf(2)) }
        val anchor = repository.savePhotoAnchor(SESSION_ID, 10_000, relativePath, tag = "撤销标记", userNote = "撤销短注")

        assertTrue(repository.undoAnchor(anchor.id))

        assertNull(database!!.mediaAnchorDao().getById(anchor.id))
        assertTrue(SearchIndexSynchronizer(database!!).search("撤销标记").isEmpty())
        assertFalse(original.exists())
        assertFalse(thumbnail.exists())
    }

    @Test
    fun bookmarksAreSkippedAndObservedInOffsetOrder() = runBlocking {
        val repository = repository()
        repository.createBookmarkAnchor(SESSION_ID, 4_000, tag = "后一个")
        repository.createBookmarkAnchor(SESSION_ID, 1_000, tag = "先一个")

        val anchors = repository.observeAnchors(SESSION_ID).first()

        assertEquals(listOf("先一个", "后一个"), anchors.map { it.tag })
        assertTrue(anchors.all { it.type == AnchorType.BOOKMARK })
        assertTrue(anchors.all { it.visionStatus.name == "SKIPPED" })
    }

    private lateinit var layout: SessionFileLayout

    private suspend fun repository(): RecordingAnchorRepository {
        val db = AudFrameDatabase.createInMemory().also { database = it }
        db.sessionDao().upsert(RecordingSession(SESSION_ID, "Session", "tutoring", createdAtEpochMs = 1L).toEntity())
        layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        return RecordingAnchorRepository(
            database = db,
            searchIndexSynchronizer = SearchIndexSynchronizer(db),
            photoFileStore = PhotoFileStore(layout, shortIdFactory = { "a1b2" }),
            burstGroupAssigner = BurstGroupAssigner(groupIdFactory = { "burst-1" }),
        )
    }

    private companion object {
        const val SESSION_ID = "session-capture"
    }
}
