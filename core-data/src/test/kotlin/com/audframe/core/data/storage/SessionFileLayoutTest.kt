package com.audframe.core.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SessionFileLayoutTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `listArchivableAudioFiles returns only m4a aac energy under chunks and ignores photos`() {
        val root = tempFolder.newFolder("sessions")
        val layout = SessionFileLayout(root)
        val chunksDir = File(root, "s1/chunks").apply { mkdirs() }
        val photosDir = File(root, "s1/photos").apply { mkdirs() }

        val m4a = File(chunksDir, "chunk_0000.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val aac = File(chunksDir, "chunk_0001.aac").apply { writeBytes(byteArrayOf(4, 5)) }
        val energy = File(chunksDir, "chunk_0000.energy").apply { writeBytes(byteArrayOf(6)) }
        File(chunksDir, "readme.txt").writeText("keep")
        File(chunksDir, "nested").apply { mkdirs() }.let { File(it, "nested.m4a").writeBytes(byteArrayOf(7)) }
        File(photosDir, "photo_000001_a1b2.jpg").writeBytes(byteArrayOf(8, 9))
        File(photosDir, "photo_000001_a1b2_thumb.jpg").writeBytes(byteArrayOf(10))

        val result = layout.listArchivableAudioFiles("s1")

        assertEquals(listOf(energy.name, m4a.name, aac.name), result.map { it.name })
    }

    @Test
    fun `listArchivableAudioFiles does not create missing session or chunks directories`() {
        val root = tempFolder.newFolder("sessions")
        val layout = SessionFileLayout(root)

        val missingSessionFiles = layout.listArchivableAudioFiles("missing-session")
        assertTrue(missingSessionFiles.isEmpty())
        assertFalse(File(root, "missing-session").exists())

        val onlyPhotos = File(root, "s2/photos").apply { mkdirs() }
        File(onlyPhotos, "p.jpg").writeBytes(byteArrayOf(1))
        assertTrue(layout.listArchivableAudioFiles("s2").isEmpty())
        assertFalse(File(root, "s2/chunks").exists())
    }

    @Test
    fun `listArchivableAudioFiles rejects invalid or path-traversal session ids`() {
        val root = tempFolder.newFolder("sessions")
        val layout = SessionFileLayout(root)
        File(root, "outside.m4a").writeBytes(byteArrayOf(1))

        listOf("", " ", "..", "../outside", "a/b", "a\\b", ".hidden", "trail.").forEach { badId ->
            assertTrue("Expected empty for invalid id '$badId'", layout.listArchivableAudioFiles(badId).isEmpty())
        }
    }

    @Test
    fun `listArchivableAudioFiles skips symbolic links if OS permits symlink creation`() {
        val root = tempFolder.newFolder("sessions")
        val layout = SessionFileLayout(root)
        val chunksDir = File(root, "s-sym/chunks").apply { mkdirs() }
        val externalTarget = tempFolder.newFile("external.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val linkFile = File(chunksDir, "chunk_0000.m4a")
        val realFile = File(chunksDir, "chunk_0001.m4a").apply { writeBytes(byteArrayOf(4, 5)) }

        val symlinkCreated = runCatching {
            Files.createSymbolicLink(linkFile.toPath(), externalTarget.toPath())
            true
        }.getOrDefault(false)

        val result = layout.listArchivableAudioFiles("s-sym")
        if (symlinkCreated) {
            assertEquals(listOf(realFile.name), result.map { it.name })
            assertTrue(externalTarget.exists())
        } else {
            assertEquals(listOf(realFile.name), result.map { it.name })
        }
    }

    @Test
    fun `deleteSessionDir recursively deletes chunks photos checkpoint and session dir`() {
        val root = tempFolder.newFolder("sessions-del")
        val layout = SessionFileLayout(root)
        val sessionDir = File(root, "s-del")
        val chunksDir = File(sessionDir, "chunks").apply { mkdirs() }
        val photosDir = File(sessionDir, "photos").apply { mkdirs() }
        val siblingDir = File(root, "s-keep").apply { mkdirs() }
        val siblingFile = File(siblingDir, "checkpoint.json").apply { writeText("{}") }

        File(chunksDir, "chunk_0000.m4a").writeBytes(byteArrayOf(1, 2, 3))
        File(chunksDir, "chunk_0000.energy").writeBytes(byteArrayOf(4))
        File(photosDir, "photo_000001_a1b2.jpg").writeBytes(byteArrayOf(5, 6))
        File(sessionDir, "checkpoint.json").writeText("{\"sessionId\":\"s-del\"}")

        assertTrue(layout.deleteSessionDir("s-del"))
        assertFalse(sessionDir.exists())
        assertTrue(siblingFile.exists())
    }

    @Test
    fun `deleteSessionDir returns true idempotently when directory does not exist without creating it`() {
        val root = tempFolder.newFolder("sessions-missing")
        val layout = SessionFileLayout(root)

        assertTrue(layout.deleteSessionDir("non-existent"))
        assertFalse(File(root, "non-existent").exists())

        val missingRoot = File(tempFolder.root, "not-created-root")
        assertTrue(SessionFileLayout(missingRoot).deleteSessionDir("any-session"))
        assertFalse(missingRoot.exists())
    }

    @Test
    fun `deleteSessionDir rejects invalid and path-traversal session ids`() {
        val root = tempFolder.newFolder("sessions-traversal")
        val layout = SessionFileLayout(root)
        val outsideDir = tempFolder.newFolder("outside-victim")
        val outsideFile = File(outsideDir, "important.txt").apply { writeText("keep") }

        listOf("", " ", "..", "../outside-victim", "a/b", "a\\b", ".hidden", "trail.").forEach { badId ->
            assertFalse("Expected false for invalid id '$badId'", layout.deleteSessionDir(badId))
        }
        assertTrue(outsideFile.exists())
    }

    @Test
    fun `deleteSessionDir does not follow symlinked session dir or nested symlinks if OS permits`() {
        val root = tempFolder.newFolder("sessions-symdel")
        val layout = SessionFileLayout(root)
        val externalDir = tempFolder.newFolder("external-dir")
        val externalFile = File(externalDir, "secret.m4a").apply { writeBytes(byteArrayOf(9, 9)) }

        val linkedSession = File(root, "s-link")
        val dirLinkCreated = runCatching {
            Files.createSymbolicLink(linkedSession.toPath(), externalDir.toPath())
            true
        }.getOrDefault(false)
        if (dirLinkCreated) {
            assertFalse(layout.deleteSessionDir("s-link"))
            assertTrue(externalFile.exists())
        }

        val realSession = File(root, "s-inner-link")
        val chunksDir = File(realSession, "chunks").apply { mkdirs() }
        val innerLink = File(chunksDir, "link.m4a")
        val fileLinkCreated = runCatching {
            Files.createSymbolicLink(innerLink.toPath(), externalFile.toPath())
            true
        }.getOrDefault(false)
        if (fileLinkCreated) {
            assertTrue(layout.deleteSessionDir("s-inner-link"))
            assertFalse(realSession.exists())
            assertTrue("External target must never be deleted via symlink", externalFile.exists())
        }
    }
}
