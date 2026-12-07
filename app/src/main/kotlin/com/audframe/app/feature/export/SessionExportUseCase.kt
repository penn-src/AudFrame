package com.audframe.app.feature.export

import androidx.room.useReaderConnection
import androidx.room.Transactor.SQLiteTransactionType
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.settings.AiSettingsStore
import com.audframe.core.domain.export.ExportBundle
import com.audframe.core.domain.export.ExportModelInfo
import com.audframe.core.domain.export.MarkdownExportInput
import com.audframe.core.domain.export.MarkdownExporter
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class ExportOutcome(
    val folderName: String,
    val assetCount: Int,
    val missingAssetCount: Int,
    val includeTranscript: Boolean,
)

enum class ExportError { SessionMissing }

class ExportException(val error: ExportError) : Exception("Session not found")

/** Loads a coherent session snapshot, then streams the export on the injected I/O dispatcher. */
class SessionExportUseCase(
    private val database: AudFrameDatabase,
    private val photoFileStore: PhotoFileStore,
    private val settingsStore: AiSettingsStore? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
    private val knownSecrets: suspend () -> List<String> = { emptyList() },
) {
    suspend fun exportToDirectory(
        sessionId: String,
        includeTranscript: Boolean,
        sink: ExportDirectorySink,
    ): Result<ExportOutcome> = exportOnIo {
        val prepared = prepare(sessionId, includeTranscript)
        writeBundle(prepared, sink)
    }

    suspend fun exportToZip(
        sessionId: String,
        includeTranscript: Boolean,
        outputDir: File,
    ): Result<ZipExportOutcome> = exportOnIo {
        val prepared = prepare(sessionId, includeTranscript)
        ZipExportBuilder.build(prepared.bundle.folderName, outputDir) { sink -> writeBundle(prepared, sink) }
    }

    private suspend fun <T> exportOnIo(block: suspend () -> T): Result<T> = withContext(ioDispatcher) {
        try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private class PreparedExport(
        val input: MarkdownExportInput,
        val bundle: ExportBundle,
        val redact: (String) -> String,
    )

    private suspend fun prepare(sessionId: String, includeTranscript: Boolean): PreparedExport {
        // Read only the three endpoint keys, solely to scrub exact matches in session text.
        // They never enter the domain input, Room snapshot, or any diagnostic message.
        val input = loadInput(sessionId, includeTranscript)
        val secrets = knownSecrets().filter(String::isNotBlank).distinct().sortedByDescending(String::length)
        val exactSecrets = secrets.takeIf(List<String>::isNotEmpty)
            ?.joinToString("|", transform = Regex::escape)?.toRegex()
        val redact: (String) -> String = { value -> exactSecrets?.replace(value, "REDACTED") ?: value }
        currentCoroutineContext().ensureActive()
        return PreparedExport(input, MarkdownExporter.export(input, redactKnownSecrets = redact), redact)
    }

    private suspend fun loadInput(sessionId: String, includeTranscript: Boolean): MarkdownExportInput {
        val (input, ledger) = database.useReaderConnection { connection ->
            connection.withTransaction(SQLiteTransactionType.DEFERRED) {
                val session = database.sessionDao().getById(sessionId)?.toDomain()
                    ?: throw ExportException(ExportError.SessionMissing)
                val notes = database.noteDocumentDao().getBySession(sessionId).map { it.toDomain() }
                val activeNote = notes.firstOrNull { it.id == session.activeNoteId } ?: notes.firstOrNull()
                val ledger = database.costLedgerDao().getBySession(sessionId).map { it.toDomain() }
                val segments = if (includeTranscript) {
                    database.transcriptSegmentDao().getBySession(sessionId).map { it.toDomain() }
                } else {
                    emptyList()
                }
                MarkdownExportInput(
                    session = session,
                    note = activeNote,
                    segments = segments,
                    anchors = database.mediaAnchorDao().getBySession(sessionId).map { it.toDomain() },
                    models = FIXTURE_MODELS,
                    totalCostUsd = ledger.sumOf { it.estimatedUsd.takeIf { usd -> usd.isFinite() && usd > 0.0 } ?: 0.0 },
                    includeTranscript = includeTranscript,
                    zoneOffset = zoneProvider().rules.getOffset(Instant.ofEpochMilli(session.createdAtEpochMs)),
                ) to ledger
            }
        }
        return input.copy(models = resolveModels(ledger, input.note))
    }

    private suspend fun resolveModels(ledger: List<CostLedgerEntry>, note: NoteDocument?): ExportModelInfo {
        // The DAO orders by creation time and id. The selected note identifies its own LLM.
        fun latest(vararg stages: PipelineStage): String? =
            ledger.lastOrNull { it.stage in stages && it.modelName.isNotBlank() }?.modelName

        val vision = latest(PipelineStage.VISION)
        val asr = latest(PipelineStage.ASR)
        val llm = note?.modelUsed?.takeIf(String::isNotBlank)
            ?: latest(PipelineStage.SUMMARY_REDUCE, PipelineStage.SUMMARY_MAP, PipelineStage.ASK_QA)
        if (vision != null && asr != null && llm != null) return ExportModelInfo(vision, asr, llm)
        val settings = settingsStore?.observeSettings()?.first()?.takeIf { it.aiModeName == "LIVE_BYOK" }
        return ExportModelInfo(
            vision ?: settings?.vision?.model?.takeIf(String::isNotBlank) ?: FIXTURE_MODELS.vision,
            asr ?: settings?.asr?.model?.takeIf(String::isNotBlank) ?: FIXTURE_MODELS.asr,
            llm ?: settings?.llm?.model?.takeIf(String::isNotBlank) ?: FIXTURE_MODELS.llm,
        )
    }

    private suspend fun writeBundle(prepared: PreparedExport, sink: ExportDirectorySink): ExportOutcome {
        val bundle = prepared.bundle
        val input = prepared.input
        var completed = false
        try {
            currentCoroutineContext().ensureActive()
            val folderName = sink.createRootFolder(bundle.folderName)
            sink.createAssetDirectory()
            val unavailable = mutableSetOf<String>()
            for (asset in bundle.assets) {
                currentCoroutineContext().ensureActive()
                val source = photoFileStore.layout.originalPhotoForExport(input.session.id, asset.sourceRelativePath)
                if (source == null || !sink.copyFile("${MarkdownExporter.ASSET_DIRECTORY}/${asset.exportFileName}", source)) {
                    unavailable += asset.anchorId
                }
            }
            val markdown = if (unavailable.isEmpty()) bundle else MarkdownExporter.export(input, unavailable, prepared.redact)
            sink.writeText(MarkdownExporter.NOTE_FILE_NAME, markdown.noteMarkdown)
            markdown.transcriptMarkdown?.let { sink.writeText(MarkdownExporter.TRANSCRIPT_FILE_NAME, it) }
            currentCoroutineContext().ensureActive()
            completed = true
            return ExportOutcome(
                folderName,
                markdown.assets.size,
                input.anchors.count { it.type == AnchorType.PHOTO } - markdown.assets.size,
                markdown.transcriptMarkdown != null,
            )
        } finally {
            if (!completed) runCatching { sink.discardIncompleteExport() }
        }
    }

    private companion object {
        val FIXTURE_MODELS = ExportModelInfo("offline-fixture", "offline-fixture", "offline-fixture")
    }
}
