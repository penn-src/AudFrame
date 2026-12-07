package com.audframe.app.pipeline

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Production [VisionImagePreparer]: decodes the local high-res original with inSampleSize, rotates
 * per EXIF, scales the long edge down to <= [MAX_LONG_EDGE_PX] and writes a JPEG at quality
 * [JPEG_QUALITY] into the cache dir. The original file is never modified; every bitmap is recycled
 * in nested `try/finally`; the temp file is deleted by the caller through [cleanup].
 */
class BitmapVisionImagePreparer(
    private val cacheDir: File,
    private val maxLongEdgePx: Int = MAX_LONG_EDGE_PX,
    private val jpegQuality: Int = JPEG_QUALITY,
) : VisionImagePreparer {

    override suspend fun prepare(originalPath: String): String = withContext(Dispatchers.IO) {
        val source = File(originalPath)
        require(source.isFile) { "Photo file not found: $originalPath" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(originalPath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Photo is not decodable: $originalPath" }

        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdgePx)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(originalPath, decodeOptions) ?: error("Unable to decode photo")
        try {
            val rotated = applyExifRotation(decoded, originalPath)
            try {
                val scaled = scaleLongEdge(rotated, maxLongEdgePx)
                try {
                    val tempFile = File(cacheDir, "vision_upload_${UUID.randomUUID()}.jpg")
                    FileOutputStream(tempFile).use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                    }
                    tempFile.absolutePath
                } finally {
                    if (scaled !== rotated) scaled.recycle()
                }
            } finally {
                if (rotated !== decoded) rotated.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    override fun cleanup(tempPath: String) {
        runCatching { File(tempPath).takeIf { it.isFile && it.name.startsWith(TEMP_PREFIX) }?.delete() }
    }

    private fun computeInSampleSize(width: Int, height: Int, target: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= target) sample *= 2
        return sample
    }

    private fun applyExifRotation(bitmap: Bitmap, path: String): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun scaleLongEdge(bitmap: Bitmap, target: Int): Bitmap {
        val longEdge = max(bitmap.width, bitmap.height)
        if (longEdge <= target) return bitmap
        val ratio = target.toDouble() / longEdge
        val w = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private companion object {
        const val MAX_LONG_EDGE_PX = 1600
        const val JPEG_QUALITY = 82
        const val TEMP_PREFIX = "vision_upload_"
    }
}
