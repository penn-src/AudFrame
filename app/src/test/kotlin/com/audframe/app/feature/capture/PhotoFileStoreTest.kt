package com.audframe.app.feature.capture

import com.audframe.core.data.storage.SessionFileLayout
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()
    private lateinit var layout: SessionFileLayout

    @Test
    fun photoAndThumbnailNamesIncludeOffsetAndUniqueShortId() {
        val store = store()

        assertEquals("photos/photo_001420_a1b2.jpg", store.photoRelativePath(1_420_000, "a1b2"))
        assertEquals("photo_001420_a1b2_thumb.jpg", store.thumbnailFileFor("session-1", "photos/photo_001420_a1b2.jpg").name)
    }

    @Test
    fun scaledDimensionsPreserveAspectRatioAndNeverUpscale() {
        assertEquals(ImageDimensions(2_400, 1_200), computeScaledDimensions(4_000, 2_000, 2_400))
        assertEquals(ImageDimensions(1_200, 2_400), computeScaledDimensions(2_000, 4_000, 2_400))
        assertEquals(ImageDimensions(800, 600), computeScaledDimensions(800, 600, 2_400))
    }

    @Test
    fun deletingPhotoRemovesOriginalAndDerivedThumbnail() = runBlocking {
        val store = store()
        val relativePath = store.photoRelativePath(10_000, "a1b2")
        val original = File(store.layout.photosDir("session-1"), "photo_000010_a1b2.jpg")
        val thumbnail = store.thumbnailFileFor("session-1", relativePath)
        original.writeBytes(byteArrayOf(1, 2, 3))
        thumbnail.writeBytes(byteArrayOf(4, 5, 6))

        store.deletePhotoFiles("session-1", relativePath)

        assertFalse(original.exists())
        assertFalse(thumbnail.exists())
    }

    @Test
    fun deletionReportsWhetherBothFilesAreGone() = runBlocking {
        val store = store()
        val deleted = store.deletePhotoFiles("session-1", "photos/photo_000010_a1b2.jpg")

        assertTrue(deleted)
    }

    private fun store(): PhotoFileStore = PhotoFileStore(
        SessionFileLayout(temporaryFolder.newFolder("sessions")).also { layout = it },
        shortIdFactory = { "a1b2" },
    )
}
