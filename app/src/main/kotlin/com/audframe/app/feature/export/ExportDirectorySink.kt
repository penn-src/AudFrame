package com.audframe.app.feature.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.audframe.core.domain.export.MarkdownExporter
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Destination for a single export. The use case calls these operations on its I/O dispatcher. */
interface ExportDirectorySink {
    fun createRootFolder(folderName: String): String
    fun createAssetDirectory()
    suspend fun writeText(relativePath: String, content: String)
    /** Returns false if the original disappeared before it could be opened. */
    suspend fun copyFile(relativePath: String, sourceFile: File): Boolean
    fun discardIncompleteExport() = Unit
}

internal const val EXPORT_BUFFER_BYTES = 8 * 1024

internal suspend fun copyExportStream(input: InputStream, output: OutputStream) {
    val context = currentCoroutineContext()
    val buffer = ByteArray(EXPORT_BUFFER_BYTES)
    while (true) {
        context.ensureActive()
        val read = input.read(buffer)
        if (read < 0) break
        output.write(buffer, 0, read)
    }
}

/** Flushes UTF-8 through a bounded encoder without closing the destination. */
internal suspend fun writeExportText(output: OutputStream, content: String) {
    val context = currentCoroutineContext()
    val writer = output.writer(Charsets.UTF_8).buffered(EXPORT_BUFFER_BYTES)
    for (offset in content.indices step EXPORT_BUFFER_BYTES) {
        context.ensureActive()
        writer.write(content, offset, minOf(EXPORT_BUFFER_BYTES, content.length - offset))
    }
    writer.flush()
}

internal fun File.openOriginal(): InputStream? = try {
    inputStream()
} catch (error: FileNotFoundException) {
    if (Files.notExists(toPath(), LinkOption.NOFOLLOW_LINKS)) null else throw error
}

internal fun safeExportSegment(name: String): String {
    require(name.isNotBlank() && name == name.trim() && !name.startsWith('.') && !name.endsWith('.') &&
        ".." !in name && name.toByteArray(Charsets.UTF_8).size <= 255 &&
        name.none { it in "/\\:*?\"<>|" || it.isISOControl() }
    ) { "Invalid export path segment" }
    return name
}

internal fun exportPathSegments(path: String): List<String> = path.split('/').map(::safeExportSegment)

internal fun exportFolderNames(base: String): Sequence<String> =
    sequenceOf(safeExportSegment(base)) + generateSequence(2) { it + 1 }.map { "${base}_$it" }

/** Filesystem sink for JVM integration tests. Every export gets a fresh child directory. */
class FileExportDirectorySink(private val rootDir: File) : ExportDirectorySink {
    private var root: File? = null

    override fun createRootFolder(folderName: String): String {
        check(root == null)
        val parent = rootDir.canonicalFile
        if (!parent.mkdirs() && !parent.isDirectory) throw IOException("Cannot open output directory")
        for (name in exportFolderNames(folderName)) {
            val candidate = File(parent, name)
            if (candidate.mkdir()) {
                root = candidate
                return name
            }
            if (!Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Cannot create export directory")
            }
        }
        error("No available export directory name")
    }

    override fun createAssetDirectory() {
        if (!target(MarkdownExporter.ASSET_DIRECTORY).mkdir()) throw IOException("Cannot create assets directory")
    }

    override suspend fun writeText(relativePath: String, content: String) {
        val file = target(relativePath)
        Files.newOutputStream(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW,
            java.nio.file.StandardOpenOption.WRITE).use { writeExportText(it, content) }
    }

    override suspend fun copyFile(relativePath: String, sourceFile: File): Boolean {
        val file = target(relativePath)
        val input = sourceFile.openOriginal() ?: return false
        input.use {
            Files.newOutputStream(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE).use { output -> copyExportStream(input, output) }
        }
        return true
    }

    override fun discardIncompleteExport() {
        val directory = root ?: return
        Files.walk(directory.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
        root = null
    }

    private fun target(relativePath: String): File {
        val directory = checkNotNull(root)
        val candidate = exportPathSegments(relativePath).fold(directory, ::File)
        require(candidate.canonicalFile == candidate.absoluteFile) { "Export path must not follow a symlink" }
        return candidate
    }
}

/** SAF adapter scoped to the tree selected in the system picker. */
class SafDocumentTreeSink(context: Context, private val treeUri: Uri) : ExportDirectorySink {
    private val context = context.applicationContext
    private var root: DocumentFile? = null
    private var assets: DocumentFile? = null

    override fun createRootFolder(folderName: String): String {
        check(root == null)
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Selected directory is unavailable")
        if (!tree.isDirectory || !tree.canWrite()) throw IOException("Selected directory is not writable")

        val existing = tree.listFiles().mapNotNull { it.name }.toHashSet()
        val name = exportFolderNames(folderName).first { it !in existing }
        val directory = tree.createDirectory(name) ?: throw IOException("Cannot create export directory")
        root = directory
        return safeExportSegment(directory.name ?: throw IOException("Cannot read export directory name"))
    }

    override fun createAssetDirectory() {
        val name = MarkdownExporter.ASSET_DIRECTORY
        assets = checkNotNull(root).createDirectory(name) ?: throw IOException("Cannot create assets directory")
        if (assets?.name != name) throw IOException("Provider changed the assets directory name")
    }

    override suspend fun writeText(relativePath: String, content: String) {
        // Use application/octet-stream so Chinese ROM SAF providers preserve the .md extension
        // without appending .txt or blocking renameTo.
        openOutput(relativePath, "application/octet-stream").use { writeExportText(it, content) }
    }

    override suspend fun copyFile(relativePath: String, sourceFile: File): Boolean {
        val input = sourceFile.openOriginal() ?: return false
        input.use { openOutput(relativePath, "image/jpeg").use { output -> copyExportStream(input, output) } }
        return true
    }

    override fun discardIncompleteExport() {
        root?.delete()
        root = null
        assets = null
    }

    private fun openOutput(relativePath: String, mimeType: String): OutputStream {
        val parts = exportPathSegments(relativePath)
        val parent = if (parts.size == 1) {
            checkNotNull(root)
        } else {
            require(parts.size == 2 && parts.first() == MarkdownExporter.ASSET_DIRECTORY)
            checkNotNull(assets)
        }
        val name = parts.last()
        val file = parent.createFile(mimeType, name) ?: throw IOException("Cannot create export file")
        if (file.name != name && (!file.renameTo(name) || file.name != name)) {
            throw IOException("Provider changed the export filename")
        }
        return context.contentResolver.openOutputStream(file.uri, "w")
            ?: throw IOException("Cannot write export file")
    }
}
