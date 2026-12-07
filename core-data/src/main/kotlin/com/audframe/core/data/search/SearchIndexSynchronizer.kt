package com.audframe.core.data.search

import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.room.PooledConnection
import androidx.room.Transactor.SQLiteTransactionType
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.SearchIndexRow
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult

/** Indexed source of a [SearchHit], stored in the FTS5 `source_type` column. */
enum class SearchSourceType { TITLE, TRANSCRIPT, VISION, NOTE, ANCHOR_NOTE }

/** One full-text search result with context around the match. */
data class SearchHit(
    val sessionId: String,
    val sourceType: SearchSourceType,
    val targetId: String,
    val offsetMs: Long,
    val snippet: String,
    val content: String,
)

/**
 * Maintains and queries the FTS5 `trigram` table. All values are bound parameters, including
 * FTS5 and LIKE queries. Short queries use LIKE because the trigram tokenizer cannot match fewer
 * than three code points.
 */
class SearchIndexSynchronizer(private val database: AudFrameDatabase) {

    suspend fun indexSessionTitle(sessionId: String, title: String) {
        replaceTarget(sessionId, SearchSourceType.TITLE, TITLE_TARGET_ID, 0L, title)
    }

    /** Replaces the session's full transcript index; pass all persisted segments for the session. */
    suspend fun indexTranscriptSegments(sessionId: String, segments: List<TranscriptSegment>) {
        database.useWriterConnection { connection ->
            connection.withTransaction(SQLiteTransactionType.IMMEDIATE) {
                usePrepared(
                    "DELETE FROM search_index_fts WHERE session_id = ? AND source_type = ?",
                ) { statement ->
                    statement.bindText(1, sessionId)
                    statement.bindText(2, SearchSourceType.TRANSCRIPT.name)
                    statement.step()
                }
                segments.filter { it.text.isNotBlank() }.forEach { segment ->
                    insertRow(this, sessionId, SearchSourceType.TRANSCRIPT, segment.id, segment.startSessionMs, segment.text)
                }
            }
        }
    }

    /** Re-indexes one sentence after an edit; blank text removes its stale row. */
    suspend fun upsertTranscriptSegment(segment: TranscriptSegment): Boolean {
        replaceTarget(
            segment.sessionId,
            SearchSourceType.TRANSCRIPT,
            segment.id,
            segment.startSessionMs,
            segment.text,
        )
        return segment.text.isNotBlank()
    }

    suspend fun indexMediaAnchor(anchor: MediaAnchor) {
        val visionText = anchor.visionResult?.let(::visionText).orEmpty()
        val noteText = listOfNotNull(anchor.tag, anchor.userNote)
            .filter(String::isNotBlank)
            .joinToString("\n")
        database.useWriterConnection { connection ->
            connection.withTransaction(SQLiteTransactionType.IMMEDIATE) {
                replaceTarget(this, anchor.sessionId, SearchSourceType.VISION, anchor.id, anchor.offsetMs, visionText)
                replaceTarget(this, anchor.sessionId, SearchSourceType.ANCHOR_NOTE, anchor.id, anchor.offsetMs, noteText)
            }
        }
    }

    suspend fun indexNoteDocument(note: NoteDocument) {
        val content = listOf(note.suggestedTitle, note.markdownBody)
            .filter(String::isNotBlank)
            .joinToString("\n")
        replaceTarget(note.sessionId, SearchSourceType.NOTE, note.id, 0L, content)
    }

    suspend fun deleteSessionIndex(sessionId: String) {
        database.useWriterConnection { connection ->
            connection.usePrepared("DELETE FROM search_index_fts WHERE session_id = ?") { statement ->
                statement.bindText(1, sessionId)
                statement.step()
            }
        }
    }

    suspend fun deleteTargetIndex(sessionId: String, sourceType: SearchSourceType, targetId: String) {
        database.useWriterConnection { connection ->
            deleteTarget(connection, sessionId, sourceType, targetId)
        }
    }

    private suspend fun replaceTarget(
        sessionId: String,
        sourceType: SearchSourceType,
        targetId: String,
        offsetMs: Long,
        content: String,
    ) {
        database.useWriterConnection { connection ->
            connection.withTransaction(SQLiteTransactionType.IMMEDIATE) {
                replaceTarget(this, sessionId, sourceType, targetId, offsetMs, content)
            }
        }
    }

    private suspend fun replaceTarget(
        connection: PooledConnection,
        sessionId: String,
        sourceType: SearchSourceType,
        targetId: String,
        offsetMs: Long,
        content: String,
    ) {
        deleteTarget(connection, sessionId, sourceType, targetId)
        if (content.isNotBlank()) insertRow(connection, sessionId, sourceType, targetId, offsetMs, content)
    }

    private suspend fun deleteTarget(
        connection: PooledConnection,
        sessionId: String,
        sourceType: SearchSourceType,
        targetId: String,
    ) {
        connection.usePrepared(
            "DELETE FROM search_index_fts WHERE session_id = ? AND source_type = ? AND target_id = ?",
        ) { statement ->
            statement.bindText(1, sessionId)
            statement.bindText(2, sourceType.name)
            statement.bindText(3, targetId)
            statement.step()
        }
    }

    private suspend fun insertRow(
        connection: PooledConnection,
        sessionId: String,
        sourceType: SearchSourceType,
        targetId: String,
        offsetMs: Long,
        content: String,
    ) {
        connection.usePrepared(
            "INSERT INTO search_index_fts(session_id, source_type, target_id, offset_ms, content) VALUES (?, ?, ?, ?, ?)",
        ) { statement ->
            statement.bindText(1, sessionId)
            statement.bindText(2, sourceType.name)
            statement.bindText(3, targetId)
            statement.bindText(4, offsetMs.toString())
            statement.bindText(5, content)
            statement.step()
        }
    }

    suspend fun search(rawQuery: String, limit: Int = 50): List<SearchHit> {
        val query = rawQuery.trim()
        if (query.isEmpty() || limit <= 0) return emptyList()
        val sql = if (hasFtsLength(query)) {
            "SELECT session_id, source_type, target_id, offset_ms, content " +
                "FROM search_index_fts WHERE search_index_fts MATCH ? ORDER BY rank LIMIT ?"
        } else {
            "SELECT session_id, source_type, target_id, offset_ms, content " +
                "FROM search_index_fts WHERE content LIKE ? ESCAPE '\\' " +
                "ORDER BY CASE source_type WHEN 'TITLE' THEN 0 WHEN 'TRANSCRIPT' THEN 1 ELSE 2 END, rowid LIMIT ?"
        }
        val rows = database.useReaderConnection { connection ->
            connection.usePrepared(sql) { statement ->
                statement.bindText(1, if (hasFtsLength(query)) buildMatchQuery(query) else buildLikePattern(query))
                statement.bindInt(2, limit)
                buildList {
                    while (statement.step()) {
                        add(
                            SearchIndexRow(
                                sessionId = statement.getText(0),
                                sourceType = statement.getText(1),
                                targetId = statement.getText(2),
                                offsetMs = statement.getText(3).toLongOrNull() ?: 0L,
                                content = statement.getText(4),
                            ),
                        )
                    }
                }
            }
        }
        return rows.distinctBy { Triple(it.sessionId, it.sourceType, it.targetId) }
            .map { it.toHit(query) }
    }

    internal fun hasFtsLength(query: String): Boolean =
        query.codePointCount(0, query.length) >= MIN_FTS_CODE_POINTS

    /** FTS phrase quoting treats punctuation as text; embedded quotes are doubled per FTS5 syntax. */
    internal fun buildMatchQuery(query: String): String = "\"${query.replace("\"", "\"\"")}\""

    internal fun buildLikePattern(query: String): String =
        "%${query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%"

    internal fun buildSnippet(content: String, query: String): String {
        if (content.length <= MAX_SNIPPET_CHARS) return content
        val index = content.indexOf(query, ignoreCase = true)
        if (index < 0) return content.take(MAX_SNIPPET_CHARS)
        val start = (index - SNIPPET_RADIUS).coerceAtLeast(0)
        val end = (index + query.length + SNIPPET_RADIUS).coerceAtMost(content.length)
        return (if (start > 0) "..." else "") + content.substring(start, end) +
            (if (end < content.length) "..." else "")
    }

    private fun SearchIndexRow.toHit(query: String): SearchHit = SearchHit(
        sessionId = sessionId,
        sourceType = runCatching { SearchSourceType.valueOf(sourceType) }.getOrDefault(SearchSourceType.NOTE),
        targetId = targetId,
        offsetMs = offsetMs,
        snippet = buildSnippet(content, query),
        content = content,
    )

    private fun visionText(result: VisionAnalysisResult): String = listOf(
        result.summary,
        result.extractedMarkdown,
        result.extractedTerms.joinToString(", "),
        result.errorDiagnosis.orEmpty(),
    ).filter(String::isNotBlank).joinToString("\n")

    private companion object {
        const val TITLE_TARGET_ID = "title"
        const val MIN_FTS_CODE_POINTS = 3
        const val SNIPPET_RADIUS = 40
        const val MAX_SNIPPET_CHARS = 240
    }
}
