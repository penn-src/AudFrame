package com.audframe.app.feature.detail

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-wide LRU for decoded photo bitmaps. The cache key includes the requested long edge so a
 * 512px thumbnail can never be served to a 1024px view. Decoding happens on [Dispatchers.IO].
 */
object PhotoBitmapCache {
    private val cache = object : LruCache<String, Bitmap>(MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1_024).coerceAtLeast(1)
    }

    private const val MAX_KB = 32_768 // 32 MB of decoded bitmaps

    suspend fun load(path: String, maxLongEdgePx: Int): Bitmap? {
        val key = cacheKey(path, maxLongEdgePx)
        cache.get(key)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.isFile) return@withContext null
            decodeSampled(file, maxLongEdgePx)?.also { cache.put(key, it) }
        }
        return bitmap
    }

    internal fun cacheKey(path: String, maxLongEdgePx: Int): String = "$path@$maxLongEdgePx"

    /** Decodes with an `inSampleSize` that keeps the long edge strictly `<=` [maxLongEdgePx]. */
    private fun decodeSampled(file: File, maxLongEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdgePx) }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }
}

/**
 * Smallest power-of-two sample whose decoded long edge is strictly `<= maxLongEdgePx`.
 * `4000x3000 @ 2048` -> 2 (the previous `>=` guard produced 1, i.e. a ~48 MB bitmap).
 */
internal fun computeSampleSize(width: Int, height: Int, maxLongEdgePx: Int): Int {
    val longEdge = maxOf(width, height)
    if (longEdge <= 0 || maxLongEdgePx <= 0) return 1
    var sample = 1
    while (longEdge / sample > maxLongEdgePx) sample *= 2
    return sample
}

/** Absolute original / thumbnail path for one anchor, resolved through the canonical [PhotoFileStore]. */
fun resolvePhotoPath(
    store: PhotoFileStore,
    sessionId: String,
    relativePath: String,
    thumbnail: Boolean,
): String = if (thumbnail) {
    store.thumbnailFileFor(sessionId, relativePath).absolutePath
} else {
    store.photoFileFor(sessionId, relativePath).absolutePath
}

/** Sealed three-state load result so a missing file never spins forever. */
sealed interface PhotoLoadState {
    data object Loading : PhotoLoadState
    data class Loaded(val bitmap: Bitmap) : PhotoLoadState
    data object Missing : PhotoLoadState
}

/**
 * Asynchronously decoded thumbnail/original with an explicit Loading / Loaded / Missing lifecycle.
 * A missing thumbnail falls back to the original path before reporting Missing. No blur effect.
 */
@Composable
fun AsyncPhotoImage(
    path: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    maxLongEdgePx: Int = 1_024,
    contentScale: ContentScale = ContentScale.Crop,
    fallbackPath: String? = null,
) {
    val state by produceState<PhotoLoadState>(initialValue = PhotoLoadState.Loading, path, fallbackPath, maxLongEdgePx) {
        value = PhotoLoadState.Loading
        val primary = PhotoBitmapCache.load(path, maxLongEdgePx)
        val resolved = primary ?: fallbackPath?.takeIf { it != path }?.let { PhotoBitmapCache.load(it, maxLongEdgePx) }
        value = resolved?.let(PhotoLoadState::Loaded) ?: PhotoLoadState.Missing
    }
    when (val current = state) {
        is PhotoLoadState.Loaded -> Image(
            bitmap = current.bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
        )
        PhotoLoadState.Missing -> Box(modifier, contentAlignment = Alignment.Center) {
            Icon(
                Icons.Rounded.BrokenImage,
                contentDescription = contentDescription,
                tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PhotoLoadState.Loading -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier, strokeWidth = 2.dp)
        }
    }
}

/** Convenience for the common "thumbnail, fall back to the original" call sites. */
@Composable
fun AsyncThumbnail(
    store: PhotoFileStore,
    sessionId: String,
    relativePath: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    maxLongEdgePx: Int = 1_024,
) {
    AsyncPhotoImage(
        path = resolvePhotoPath(store, sessionId, relativePath, thumbnail = true),
        fallbackPath = resolvePhotoPath(store, sessionId, relativePath, thumbnail = false),
        contentDescription = contentDescription,
        modifier = modifier,
        maxLongEdgePx = maxLongEdgePx,
    )
}

/** Resolves a photo's display label; kept here so list rows and the viewer share one implementation. */
@Composable
fun rememberPhotoMissingLabel(): String = stringResource(R.string.detail_photo_missing)
