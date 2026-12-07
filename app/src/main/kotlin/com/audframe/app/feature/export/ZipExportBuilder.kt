package com.audframe.app.feature.export

import com.audframe.core.domain.export.MarkdownExporter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ZipExportOutcome(
    val zipFile: File,
    val folderName: String,
    val assetCount: Int,
    val missingAssetCount: Int,
    val includeTranscript: Boolean,
)

object ZipExportBuilder {
    internal const val MAX_AGE_MS = 24L * 60 * 60 * 1_000
    private const val MAX_ARCHIVES = 5
    private val cacheLock = Mutex()

    /** Invoked by [SessionExportUseCase] on its I/O dispatcher. Publishes only finished archives. */
    internal suspend fun build(
        folderName: String,
        outputDir: File,
        write: suspend (ExportDirectorySink) -> ExportOutcome,
    ): ZipExportOutcome = cacheLock.withLock {
        safeExportSegment(folderName)
        if (!outputDir.mkdirs() && !outputDir.isDirectory) throw IOException("Cannot open export cache")
        val archive = exportFolderNames(folderName).map { File(outputDir, "$it.zip") }
            .first { !Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        pruneOldZips(outputDir, System.currentTimeMillis(), MAX_ARCHIVES, MAX_AGE_MS)

        val temporary = Files.createTempFile(outputDir.toPath(), "AudFrame-export-", ".tmp")
        try {
            val outcome = ZipOutputStream(Files.newOutputStream(temporary).buffered(EXPORT_BUFFER_BYTES)).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                write(ZipDirectorySink(zip))
            }
            currentCoroutineContext().ensureActive()
            Files.move(temporary, archive.toPath())
            ZipExportOutcome(archive, outcome.folderName, outcome.assetCount, outcome.missingAssetCount, outcome.includeTranscript)
        } finally {
            runCatching { Files.deleteIfExists(temporary) }
        }
    }

    internal fun pruneOldZips(outputDir: File, nowMs: Long, maxStaleZips: Int, maxAgeMs: Long) {
        val children = outputDir.listFiles().orEmpty().filter {
            Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
        children.filter { it.name.startsWith("AudFrame-export-") && it.extension == "tmp" && nowMs - it.lastModified() > maxAgeMs }
            .forEach { it.delete() }
        children.filter { it.name.startsWith("AudFrame_") && it.extension == "zip" }
            .sortedByDescending(File::lastModified)
            .forEachIndexed { index, file ->
                if (nowMs - file.lastModified() > maxAgeMs || index >= maxStaleZips - 1) file.delete()
            }
    }

    private class ZipDirectorySink(private val zip: ZipOutputStream) : ExportDirectorySink {
        private lateinit var folder: String

        override fun createRootFolder(folderName: String): String {
            folder = safeExportSegment(folderName)
            zip.putNextEntry(ZipEntry("$folder/"))
            zip.closeEntry()
            return folder
        }

        override fun createAssetDirectory() {
            zip.putNextEntry(ZipEntry("$folder/${MarkdownExporter.ASSET_DIRECTORY}/"))
            zip.closeEntry()
        }

        override suspend fun writeText(relativePath: String, content: String) {
            zip.putNextEntry(ZipEntry(entryPath(relativePath)))
            writeExportText(zip, content)
            zip.closeEntry()
        }

        override suspend fun copyFile(relativePath: String, sourceFile: File): Boolean {
            val path = entryPath(relativePath)
            val input = sourceFile.openOriginal() ?: return false
            input.use {
                zip.putNextEntry(ZipEntry(path))
                copyExportStream(input, zip)
                zip.closeEntry()
            }
            return true
        }

        private fun entryPath(relativePath: String): String =
            "$folder/${exportPathSegments(relativePath).joinToString("/")}"
    }
}
