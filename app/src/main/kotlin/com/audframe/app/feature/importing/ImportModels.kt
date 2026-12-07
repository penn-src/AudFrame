package com.audframe.app.feature.importing

import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.timeline.ExifTimestampMetadata
import java.io.File
import java.util.Locale

enum class SupportedAudioFormat(
    val extension: String,
    val mimeTypes: Set<String>,
) {
    M4A(
        extension = "m4a",
        mimeTypes = setOf("audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm"),
    ),
    MP3(
        extension = "mp3",
        mimeTypes = setOf("audio/mpeg", "audio/mp3"),
    ),
    WAV(
        extension = "wav",
        mimeTypes = setOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/raw"),
    ),
    AAC(
        extension = "aac",
        mimeTypes = setOf("audio/aac", "audio/aac-adts", "audio/x-aac"),
    ),
    OGG(
        extension = "ogg",
        mimeTypes = setOf("audio/ogg", "application/ogg", "audio/vorbis", "audio/opus"),
    ),
    ;

    companion object {
        private val KNOWN_UNSUPPORTED_EXTENSIONS = setOf(
            "txt", "md", "pdf", "doc", "docx", "json", "xml", "zip",
            "jpg", "jpeg", "png", "webp", "heic", "gif", "bmp", "mp4", "mkv", "mov", "avi",
        )

        fun resolve(displayName: String?, mimeType: String?): SupportedAudioFormat? {
            val ext = displayName
                ?.substringAfterLast('.', "")
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotBlank() && displayName.contains('.') }

            if (ext != null) {
                when (ext) {
                    "m4a", "mp4a" -> return M4A
                    "mp3" -> return MP3
                    "wav", "wave" -> return WAV
                    "aac", "adts" -> return AAC
                    "ogg", "oga", "opus" -> return OGG
                    "mp4" -> if (mimeType?.startsWith("audio/", ignoreCase = true) == true) return M4A
                    else -> if (ext in KNOWN_UNSUPPORTED_EXTENSIONS) return null
                }
            }

            val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (normalizedMime != null) {
                entries.firstOrNull { normalizedMime in it.mimeTypes }?.let { return it }
            }
            return null
        }
    }
}

data class ImportSourceMetadata(
    val displayName: String,
    val format: SupportedAudioFormat,
    val mimeType: String?,
    val sizeBytes: Long?,
    val lastModifiedEpochMs: Long?,
    val referenceTimeKnown: Boolean,
) {
    fun defaultTitle(fallbackTitle: String): String {
        val base = displayName.substringBeforeLast('.').trim()
        return base.ifEmpty { fallbackTitle }
    }
}

data class ImportAudioProgress(
    val fraction: Float,
    val decodedDurationMs: Long,
    val completedChunks: Int,
)

enum class ImportFailureReason {
    UNSUPPORTED_FORMAT,
    READ_FAILED,
    DECODE_FAILED,
    NO_AUDIO_FRAMES,
    ENCODE_FAILED,
}

sealed interface AudioImportResult {
    data class Success(val staged: StagedAudioImport) : AudioImportResult
    data class Failure(
        val reason: ImportFailureReason,
        val message: String,
        val cause: Throwable? = null,
    ) : AudioImportResult
}

data class StagedAudioImport(
    val sessionId: String,
    val chunks: List<AudioChunk>,
    val totalDurationMs: Long,
    val speechDurationMs: Long,
    val sourceMetadata: ImportSourceMetadata,
    val stagingImportDir: File,
)

data class StagedImportPhoto(
    val id: String,
    val displayName: String,
    val stagedSourceFile: File,
    val previewThumbFile: File?,
    val exifMetadata: ExifTimestampMetadata,
    val photoEpochMs: Long?,
    val offsetMs: Long,
    val matchedByExif: Boolean,
    val manuallyAdjusted: Boolean = false,
)

data class CommittedImportSession(
    val session: RecordingSession,
    val chunks: List<AudioChunk>,
    val anchors: List<MediaAnchor>,
)
