package com.audframe.core.data.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

/**
 * Canonical on-disk layout for each recording session.
 * See `docs/ARCHITECTURE.md` Section 4.1.
 */
class SessionFileLayout(private val sessionsRootDir: File) {

    fun sessionDir(sessionId: String): File = File(sessionsRootDir, sessionId).apply { mkdirs() }

    fun chunksDir(sessionId: String): File = File(sessionDir(sessionId), "chunks").apply { mkdirs() }

    fun photosDir(sessionId: String): File = File(sessionDir(sessionId), "photos").apply { mkdirs() }

    /**
     * Read-only enumeration of archivable audio files (`chunks/` *.m4a, *.aac, *.energy).
     * Never creates directories and never follows symbolic links.
     */
    fun listArchivableAudioFiles(sessionId: String): List<File> {
        if (!isFileName(sessionId)) return emptyList()
        val root = sessionsRootDir.canonicalFile
        val sessionDir = File(root, sessionId)
        if (!isRealDirectory(sessionDir, expectedParent = root)) return emptyList()
        val chunksDir = File(sessionDir, "chunks")
        if (!isRealDirectory(chunksDir, expectedParent = sessionDir)) return emptyList()
        val entries = chunksDir.listFiles() ?: return emptyList()
        return entries
            .filter { file ->
                val name = file.name
                isFileName(name) &&
                    name.substringAfterLast('.', "").lowercase(Locale.US) in ARCHIVABLE_EXTENSIONS &&
                    isRealRegularFile(file, expectedParent = chunksDir)
            }
            .sortedBy { it.name }
    }

    /** Resolves an existing original without creating directories or following symbolic links. */
    fun originalPhotoForExport(sessionId: String, relativePath: String): File? {
        val name = relativePath.removePrefix("photos/")
        if (name == relativePath || !isFileName(name) || !isFileName(sessionId)) return null
        if (name.substringBeforeLast('.').endsWith("_thumb", ignoreCase = true)) return null
        val root = sessionsRootDir.canonicalFile
        val photo = File(File(File(root, sessionId), "photos"), name)
        if (photo.canonicalFile != photo.absoluteFile) return null
        return photo.takeIf { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
    }

    /**
     * Safely deletes the entire on-disk directory of a session (`chunks/`, `photos/`,
     * `checkpoint.json`, etc.) without ever calling `mkdirs()` or following symbolic links.
     *
     * Returns `true` when the directory is removed or already absent; `false` if [sessionId]
     * is invalid, the root/session directory is a symlink, or any entry fails to delete.
     */
    fun deleteSessionDir(sessionId: String): Boolean {
        if (!isFileName(sessionId)) return false
        val rawRootPath = sessionsRootDir.toPath()
        if (!Files.exists(rawRootPath, LinkOption.NOFOLLOW_LINKS)) return true
        if (Files.isSymbolicLink(rawRootPath) || !Files.isDirectory(rawRootPath, LinkOption.NOFOLLOW_LINKS)) {
            return false
        }
        val root = try {
            sessionsRootDir.canonicalFile
        } catch (_: Exception) {
            return false
        }
        val rootPath = root.toPath()
        if (Files.isSymbolicLink(rootPath) || !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            return false
        }
        val sessionDir = File(root, sessionId)
        val sessionPath = sessionDir.toPath()
        if (!Files.exists(sessionPath, LinkOption.NOFOLLOW_LINKS)) return true
        if (!isRealDirectory(sessionDir, expectedParent = root)) return false
        return deleteDirectoryRecursivelyNoFollow(sessionDir, expectedParent = root)
    }

    private fun deleteDirectoryRecursivelyNoFollow(dir: File, expectedParent: File): Boolean {
        if (!isRealDirectory(dir, expectedParent)) return false
        val children = dir.listFiles() ?: return false
        var allDeleted = true
        for (child in children) {
            val childPath = child.toPath()
            val deleted = try {
                when {
                    Files.isSymbolicLink(childPath) -> {
                        Files.deleteIfExists(childPath)
                        !Files.exists(childPath, LinkOption.NOFOLLOW_LINKS)
                    }
                    Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS) -> {
                        deleteDirectoryRecursivelyNoFollow(child, expectedParent = dir)
                    }
                    else -> {
                        if (isRealRegularFile(child, expectedParent = dir)) {
                            Files.deleteIfExists(childPath)
                            !Files.exists(childPath, LinkOption.NOFOLLOW_LINKS)
                        } else {
                            false
                        }
                    }
                }
            } catch (_: Exception) {
                false
            }
            if (!deleted) allDeleted = false
        }
        if (!allDeleted) return false
        return try {
            Files.deleteIfExists(dir.toPath())
            !Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            false
        }
    }

    private fun isRealDirectory(dir: File, expectedParent: File): Boolean {
        val path = dir.toPath()
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return false
        val canonical = dir.canonicalFile
        return canonical == dir.absoluteFile && canonical.parentFile == expectedParent.canonicalFile
    }

    private fun isRealRegularFile(file: File, expectedParent: File): Boolean {
        val path = file.toPath()
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        val canonical = file.canonicalFile
        return canonical == file.absoluteFile && canonical.parentFile == expectedParent.canonicalFile
    }

    private fun isFileName(value: String): Boolean = value.isNotBlank() && value == value.trim() &&
        !value.startsWith('.') && !value.endsWith('.') && ".." !in value &&
        value.none { it in "/\\:*?\"<>|" || it.isISOControl() }

    private companion object {
        val ARCHIVABLE_EXTENSIONS = setOf("m4a", "aac", "energy")
    }

    fun checkpointFile(sessionId: String): File = File(sessionDir(sessionId), "checkpoint.json")

    fun rawAacChunkFile(sessionId: String, chunkIndex: Int): File =
        File(chunksDir(sessionId), "chunk_%04d.aac".format(chunkIndex))

    fun m4aChunkFile(sessionId: String, chunkIndex: Int): File =
        File(chunksDir(sessionId), "chunk_%04d.m4a".format(chunkIndex))

    fun energyProfileFile(sessionId: String, chunkIndex: Int): File =
        File(chunksDir(sessionId), "chunk_%04d.energy".format(chunkIndex))
}
