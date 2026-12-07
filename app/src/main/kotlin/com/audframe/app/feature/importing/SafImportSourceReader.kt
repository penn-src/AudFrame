package com.audframe.app.feature.importing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.audframe.core.domain.timeline.ExifTimestampMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class InspectedAudioMeta(
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val lastModifiedEpochMs: Long?,
)

data class InspectedPhotoCopy(
    val displayName: String,
    val exifMetadata: ExifTimestampMetadata,
    val stagedSourceFile: File,
    val previewThumbFile: File?,
)

/**
 * Abstraction over Android SAF `ContentResolver` so import orchestration can be tested in JVM
 * unit tests without Robolectric.
 */
interface ImportContentSource {
    suspend fun inspectAudio(uriString: String): InspectedAudioMeta
    suspend fun copyAudioToFile(uriString: String, targetFile: File): Long
    suspend fun enrichAudioTimestampIfMissing(copiedFile: File, currentLastModifiedMs: Long?): Long?
    suspend fun copyPhotoAndReadExif(
        uriString: String,
        targetPhotoFile: File,
        targetThumbFile: File,
    ): InspectedPhotoCopy
}

class AndroidSafContentSource(
    private val context: Context,
) : ImportContentSource {

    override suspend fun inspectAudio(uriString: String): InspectedAudioMeta = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver
        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        var displayName: String? = null
        var sizeBytes: Long? = null
        var lastModifiedMs: Long? = null

        val projection = arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val queried = runCatching {
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (modIdx >= 0 && !cursor.isNull(modIdx)) {
                        lastModifiedMs = cursor.getLong(modIdx).takeIf { it > 0L }
                    }
                }
            }
        }
        if (queried.isFailure) {
            // Some third-party SAF providers reject COLUMN_LAST_MODIFIED in projection; retry minimal query.
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        val resolvedName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "imported_audio"

        InspectedAudioMeta(
            displayName = resolvedName,
            mimeType = mimeType,
            sizeBytes = sizeBytes?.takeIf { it >= 0L },
            lastModifiedEpochMs = lastModifiedMs,
        )
    }

    override suspend fun copyAudioToFile(uriString: String, targetFile: File): Long = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        targetFile.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open audio stream for $uriString")
        input.use { stream ->
            FileOutputStream(targetFile).use { output ->
                val copied = stream.copyTo(output, COPY_BUFFER_BYTES)
                output.flush()
                copied
            }
        }
    }

    override suspend fun enrichAudioTimestampIfMissing(
        copiedFile: File,
        currentLastModifiedMs: Long?,
    ): Long? = withContext(Dispatchers.IO) {
        if (currentLastModifiedMs != null && currentLastModifiedMs > 0L) {
            return@withContext currentLastModifiedMs
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(copiedFile.absolutePath)
            val rawDate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            parseMediaMetadataDate(rawDate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    override suspend fun copyPhotoAndReadExif(
        uriString: String,
        targetPhotoFile: File,
        targetThumbFile: File,
    ): InspectedPhotoCopy = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver
        var displayName: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) displayName = cursor.getString(idx)
                }
            }
        }

        // Extract EXIF directly from the source stream before any compression or copying mutates it.
        val exifMetadata = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                readExifTimestampMetadata(ExifInterface(stream))
            }
        }.getOrNull() ?: ExifTimestampMetadata()

        targetPhotoFile.parentFile?.mkdirs()
        val input = resolver.openInputStream(uri)
            ?: throw IOException("Unable to open image stream for $uriString")
        input.use { stream ->
            FileOutputStream(targetPhotoFile).use { output ->
                stream.copyTo(output, COPY_BUFFER_BYTES)
                output.flush()
            }
        }

        // If the first stream pass couldn't parse EXIF (e.g. non-mark stream), retry from local file.
        val resolvedExif = if (
            exifMetadata.dateTimeOriginal == null &&
            exifMetadata.dateTimeDigitized == null &&
            exifMetadata.dateTime == null
        ) {
            runCatching {
                FileInputStream(targetPhotoFile).use { local ->
                    readExifTimestampMetadata(ExifInterface(local))
                }
            }.getOrDefault(exifMetadata)
        } else {
            exifMetadata
        }

        val thumbCreated = createPreviewThumbnail(targetPhotoFile, targetThumbFile)

        InspectedPhotoCopy(
            displayName = displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "photo.jpg",
            exifMetadata = resolvedExif,
            stagedSourceFile = targetPhotoFile,
            previewThumbFile = targetThumbFile.takeIf { thumbCreated },
        )
    }

    private fun createPreviewThumbnail(sourceFile: File, thumbFile: File): Boolean {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > PREVIEW_THUMB_EDGE) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts) ?: return false
            try {
                val orientation = runCatching {
                    ExifInterface(sourceFile.absolutePath)
                        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                val oriented = rotateForPreview(decoded, orientation)
                try {
                    thumbFile.parentFile?.mkdirs()
                    FileOutputStream(thumbFile).use { out ->
                        oriented.compress(Bitmap.CompressFormat.JPEG, 78, out)
                        out.flush()
                    }
                    true
                } finally {
                    if (oriented !== decoded) oriented.recycle()
                }
            } finally {
                decoded.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    private fun rotateForPreview(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    internal companion object {
        private const val COPY_BUFFER_BYTES = 32 * 1024
        private const val PREVIEW_THUMB_EDGE = 320

        fun readExifTimestampMetadata(exif: ExifInterface): ExifTimestampMetadata =
            ExifTimestampMetadata(
                dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                dateTimeDigitized = exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME),
                offsetTimeOriginal = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                subSecTimeOriginal = exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL),
            )

        internal fun parseMediaMetadataDate(raw: String?): Long? {
            val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
            val patterns = listOf(
                "yyyyMMdd'T'HHmmss.SSS'Z'" to true,
                "yyyyMMdd'T'HHmmss'Z'" to true,
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" to true,
                "yyyy-MM-dd'T'HH:mm:ss'Z'" to true,
                "yyyyMMdd'T'HHmmss" to false,
                "yyyy-MM-dd HH:mm:ss" to false,
                "yyyy MM dd" to false,
            )
            for ((pattern, isUtc) in patterns) {
                try {
                    val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                        if (isUtc) timeZone = TimeZone.getTimeZone("UTC")
                    }
                    val parsed = fmt.parse(trimmed)?.time
                    if (parsed != null && parsed > 0L) return parsed
                } catch (_: Exception) {
                    // Try next MediaMetadataRetriever date format.
                }
            }
            return null
        }
    }
}
