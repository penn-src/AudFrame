package com.audframe.app.recording

import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.ChannelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingCheckpointStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun checkpoint(id: String, index: Int = 0) = RecordingCheckpoint(
        id, "会议", "meeting", ChannelMode.MONO, 16_000, 1, index,
        RecordingFormat.chunkRelativePath(index, "aac"), null, 0, 100, 200, index,
    )

    @Test fun `atomic write read and replacement leave no tmp file`() {
        val layout = SessionFileLayout(temp.root)
        val store = RecordingCheckpointStore(layout)
        store.write(checkpoint("s1"))
        store.write(checkpoint("s1", 2).copy(updatedAtEpochMs = 300))
        assertEquals(2, store.read("s1")?.chunkIndex)
        assertFalse(File(layout.sessionDir("s1"), "checkpoint.json.tmp").exists())
        assertTrue(store.delete("s1"))
        assertNull(store.read("s1"))
    }

    @Test fun `scan all ignores corrupt json and mismatched session ids`() {
        val root = temp.root
        val store = RecordingCheckpointStore(SessionFileLayout(root))
        store.write(checkpoint("a")); store.write(checkpoint("b"))
        File(root, "corrupt").mkdirs()
        File(root, "corrupt/checkpoint.json").writeText("{broken")
        File(root, "wrong").mkdirs()
        File(root, "wrong/checkpoint.json").writeText(RecordingJson.json.encodeToString(RecordingCheckpoint.serializer(), checkpoint("other")))
        assertEquals(listOf("a", "b"), store.scanAll(root).map { it.sessionId })
        assertNull(store.read("corrupt"))
    }
}
