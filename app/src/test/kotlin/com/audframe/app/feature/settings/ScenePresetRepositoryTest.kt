package com.audframe.app.feature.settings

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.domain.model.ScenePreset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenePresetRepositoryTest {
    private val database = AudFrameDatabase.createInMemory()
    private var nextId = 0
    private val repository = ScenePresetRepository(database.scenePresetDao()) { "fixed%04d".format(nextId++) }
    @After fun tearDown() = database.close()

    @Test fun `four built in seeds are present`() = runBlocking {
        assertEquals(listOf("interview", "lecture", "meeting", "tutoring"), database.scenePresetDao().getAll().map { it.id }.sorted())
    }
    @Test fun `create edit duplicate and deletion preserve built in rules`() = runBlocking {
        val custom = repository.saveCustomOrEdit(preset().copy(id = "", name = "Custom", isBuiltIn = true))
        assertEquals("custom_fixed0000", custom.id)
        assertFalse(custom.isBuiltIn)
        val copy = repository.duplicateAsCustom("tutoring", " copy")
        assertNotNull(copy)
        assertFalse(copy!!.isBuiltIn)
        val editedBuiltIn = repository.saveCustomOrEdit(repository.getById("tutoring")!!.copy(name = "Edited", isBuiltIn = false))
        assertTrue(editedBuiltIn.isBuiltIn)
        assertEquals("tutoring", editedBuiltIn.id)
        assertFalse(repository.deleteCustom("tutoring"))
        assertTrue(repository.deleteCustom(custom.id))
    }
    private fun preset() = ScenePreset("tutoring", "Scene", "Description", com.audframe.core.domain.model.ChannelMode.MONO, "Vision", "Summary", listOf("Tag"))
}
