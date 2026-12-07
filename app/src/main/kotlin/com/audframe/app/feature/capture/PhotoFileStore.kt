package com.audframe.app.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.audframe.core.data.storage.SessionFileLayout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ImageDimensions(val width: Int, val height: Int)

data class StoredPhotoFiles(
    val photoRelativePath: String,
    val thumbnailRelativePath: String,
)

fun computeScaledDimensions(width: Int, height: Int, maxLongEdge: Int): ImageDimensions {
    require(width > 0 && height > 0 && maxLongEdge > 0)
    val scale = minOf(1.0, maxLongEdge.toDouble() / maxOf(width, height))
    return ImageDimensions(
        width = (width * scale).toInt().coerceAtLeast(1),
        height = (height * scale).toInt().coerceAtLeast(1),
    )
}

/** Owns JPEG orientation, downsampling, thumbnail generation, and atomic per-file writes. */
class PhotoFileStore(
    val layout: SessionFileLayout,
    private val shortIdFactory: () -> String = { UUID.randomUUID().toString().take(8) },
) {
    private val processingLock = Mutex()

    fun photoRelativePath(offsetMs: Long, shortId: String = shortIdFactory()): String {
        val safeId = shortId.filter { it.isLetterOrDigit() }.take(8)
        require(safeId.isNotEmpty()) { "Photo id must contain a letter or digit" }
        val seconds = offsetMs.coerceAtLeast(0L) / 1_000L
        return "photos/${String.format(Locale.ROOT, "photo_%06d_%s.jpg", seconds, safeId)}"
    }

    fun photoFileFor(sessionId: String, photoRelativePath: String): File = resolvePhotoFile(sessionId, photoRelativePath)

    fun thumbnailFileFor(sessionId: String, photoRelativePath: String): File {
        val original = resolvePhotoFile(sessionId, photoRelativePath)
        require(original.extension.equals("jpg", ignoreCase = true))
        return File(original.parentFile, "${original.nameWithoutExtension}_thumb.jpg")
    }

    suspend fun saveCapturedJpeg(
        sessionId: String,
        offsetMs: Long,
        jpegBytes: ByteArray,
        rotationDegrees: Int = 0,
    ): StoredPhotoFiles = processingLock.withLock {
        require(jpegBytes.isNotEmpty())
        val relativePath = photoRelativePath(offsetMs)
        val (originalFile, thumbnailFile) = withContext(Dispatchers.IO) {
            photoFileFor(sessionId, relativePath) to thumbnailFileFor(sessionId, relativePath)
        }
        val encoded = withContext(Dispatchers.Default) { encodeImages(jpegBytes, rotationDegrees) }

        withContext(Dispatchers.IO) {
            val tempOriginal = File(originalFile.parentFile, ".${originalFile.name}.${UUID.randomUUID()}.tmp")
            val tempThumbnail = File(thumbnailFile.parentFile, ".${thumbnailFile.name}.${UUID.randomUUID()}.tmp")
            try {
                writeAndReplace(tempOriginal, originalFile, encoded.first)
                writeAndReplace(tempThumbnail, thumbnailFile, encoded.second)
            } catch (error: Exception) {
                originalFile.delete()
                thumbnailFile.delete()
                throw error
            } finally {
                tempOriginal.delete()
                tempThumbnail.delete()
            }
        }
        val thumbnailRelativePath = relativePath.removeSuffix(".jpg") + "_thumb.jpg"
        StoredPhotoFiles(relativePath, thumbnailRelativePath)
    }

    suspend fun deletePhotoFiles(sessionId: String, photoRelativePath: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val original = resolvePhotoFile(sessionId, photoRelativePath)
            val thumbnail = thumbnailFileFor(sessionId, photoRelativePath)
            val originalDeleted = deleteIfPresent(original)
            val thumbnailDeleted = deleteIfPresent(thumbnail)
            originalDeleted && thumbnailDeleted
        }.getOrDefault(false)
    }

    private fun resolvePhotoFile(sessionId: String, photoRelativePath: String): File {
        require(photoRelativePath.startsWith("photos/")) { "Photo path must be relative to photos/" }
        val photosDir = layout.photosDir(sessionId).canonicalFile
        val file = File(photosDir, photoRelativePath.removePrefix("photos/")).canonicalFile
        require(file.parentFile == photosDir) { "Photo path escapes the session photos directory" }
        return file
    }

    private fun encodeImages(jpegBytes: ByteArray, rotationDegrees: Int): Pair<ByteArray, ByteArray> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, options)
        require(options.outWidth > 0 && options.outHeight > 0) { "Captured image is not a valid JPEG" }
        var sampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / sampleSize > ORIGINAL_MAX_EDGE) sampleSize *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, options)
            ?: throw IOException("Unable to decode captured JPEG")
        try {
            val oriented = orientBitmap(decoded, jpegBytes, rotationDegrees)
            try {
                val originalDimensions = computeScaledDimensions(oriented.width, oriented.height, ORIGINAL_MAX_EDGE)
                val originalBitmap = resize(oriented, originalDimensions)
                try {
                    val thumbnailBitmap = resize(
                        originalBitmap,
                        computeScaledDimensions(originalBitmap.width, originalBitmap.height, THUMBNAIL_MAX_EDGE),
                    )
                    try {
                        return compress(originalBitmap, ORIGINAL_QUALITY) to compress(thumbnailBitmap, THUMBNAIL_QUALITY)
                    } finally {
                        if (thumbnailBitmap !== originalBitmap) thumbnailBitmap.recycle()
                    }
                } finally {
                    if (originalBitmap !== oriented) originalBitmap.recycle()
                }
            } finally {
                if (oriented !== decoded) oriented.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun orientBitmap(bitmap: Bitmap, jpegBytes: ByteArray, rotationDegrees: Int): Bitmap {
        val orientation = ExifInterface(ByteArrayInputStream(jpegBytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        if ((orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) && rotationDegrees % 360 != 0) {
            matrix.setRotate(rotationDegrees.toFloat())
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun resize(bitmap: Bitmap, dimensions: ImageDimensions): Bitmap =
        if (bitmap.width == dimensions.width && bitmap.height == dimensions.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, dimensions.width, dimensions.height, true)
        }

    private fun compress(bitmap: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().use { output ->
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "Unable to encode JPEG" }
        output.toByteArray()
    }

    private fun writeAndReplace(temp: File, destination: File, bytes: ByteArray) {
        FileOutputStream(temp).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        if (!temp.renameTo(destination)) throw IOException("Unable to atomically save ${destination.name}")
    }

    private fun deleteIfPresent(file: File): Boolean = !file.exists() || file.delete()

    private companion object {
        const val ORIGINAL_MAX_EDGE = 2_400
        const val THUMBNAIL_MAX_EDGE = 480
        const val ORIGINAL_QUALITY = 90
        const val THUMBNAIL_QUALITY = 80
    }
}
