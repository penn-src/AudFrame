package com.audframe.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.audframe.core.data.db.EntityMappers.toEntity

@Database(
    entities = [
        SessionEntity::class,
        AudioChunkEntity::class,
        MediaAnchorEntity::class,
        TranscriptSegmentEntity::class,
        NoteDocumentEntity::class,
        ScenePresetEntity::class,
        CostLedgerEntryEntity::class,
        QaMessageEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AudFrameDatabase : RoomDatabase() {

    abstract fun sessionDao(): SessionDao
    abstract fun audioChunkDao(): AudioChunkDao
    abstract fun mediaAnchorDao(): MediaAnchorDao
    abstract fun transcriptSegmentDao(): TranscriptSegmentDao
    abstract fun noteDocumentDao(): NoteDocumentDao
    abstract fun scenePresetDao(): ScenePresetDao
    abstract fun costLedgerDao(): CostLedgerDao
    abstract fun qaMessageDao(): QaMessageDao

    companion object {
        const val DB_NAME = "audframe.db"
        const val SCHEMA_VERSION = 2

        /** Matches docs/ARCHITECTURE.md section 4.2 (FTS5, trigram tokenizer). */
        internal const val FTS_TABLE_NAME = "search_index_fts"

        private const val FTS_CREATE_SQL =
            "CREATE VIRTUAL TABLE IF NOT EXISTS search_index_fts USING fts5(" +
                "session_id UNINDEXED, source_type UNINDEXED, target_id UNINDEXED, " +
                "offset_ms UNINDEXED, content, tokenize = 'trigram')"

        /**
         * Keeps the FTS rows of a session in sync when the session row itself is removed.
         * SQLite does not cascade foreign keys into virtual tables, so any explicit session
         * deletion must remove its search rows as well. Session upserts use in-place updates.
         */
        private const val SESSIONS_DELETE_TRIGGER_SQL =
            "CREATE TRIGGER IF NOT EXISTS sessions_search_index_delete " +
                "AFTER DELETE ON sessions BEGIN " +
                "DELETE FROM search_index_fts WHERE session_id = old.id; " +
                "END"

        /**
         * Upgrade path for the v1 database already installed on the iQOO device:
         * `sessions` keeps its data, every other table is created by Room, and the FTS5
         * virtual table plus its trigger are added here.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                MIGRATION_TABLES.forEach { connection.execute(it) }
                createSearchIndexObjects(connection)
                seedBuiltInScenePresets(connection)
            }
        }

        private val MIGRATION_TABLES = listOf(
            """CREATE TABLE IF NOT EXISTS audio_chunks (
                id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, chunk_index INTEGER NOT NULL,
                filePath TEXT NOT NULL, startSessionMs INTEGER NOT NULL, actualDurationMs INTEGER NOT NULL,
                hasSpeech INTEGER NOT NULL, channelEnergyProfilePath TEXT, asrStatus TEXT NOT NULL,
                asrError TEXT, FOREIGN KEY(session_id) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS index_audio_chunks_session_id_chunk_index ON audio_chunks(session_id, chunk_index)",
            """CREATE TABLE IF NOT EXISTS media_anchors (
                id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, type TEXT NOT NULL, offsetMs INTEGER NOT NULL,
                burstGroupId TEXT, tag TEXT, userNote TEXT, photoRelativePath TEXT, visionStatus TEXT NOT NULL,
                visionResult TEXT, FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_media_anchors_sessionId_offsetMs ON media_anchors(sessionId, offsetMs)",
            """CREATE TABLE IF NOT EXISTS transcript_segments (
                id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, chunkId TEXT NOT NULL,
                startSessionMs INTEGER NOT NULL, endSessionMs INTEGER NOT NULL, speakerLabel TEXT,
                text TEXT NOT NULL, confidence REAL,
                FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(chunkId) REFERENCES audio_chunks(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_transcript_segments_sessionId_startSessionMs ON transcript_segments(sessionId, startSessionMs)",
            "CREATE INDEX IF NOT EXISTS index_transcript_segments_chunkId ON transcript_segments(chunkId)",
            """CREATE TABLE IF NOT EXISTS note_documents (
                id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, presetId TEXT NOT NULL, modelUsed TEXT NOT NULL,
                createdAtEpochMs INTEGER NOT NULL, suggestedTitle TEXT NOT NULL, markdownBody TEXT NOT NULL,
                citations TEXT NOT NULL, FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_note_documents_sessionId ON note_documents(sessionId)",
            """CREATE TABLE IF NOT EXISTS scene_presets (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL,
                recommendedChannelMode TEXT NOT NULL, visionSystemPrompt TEXT NOT NULL,
                summarySystemPrompt TEXT NOT NULL, quickTags TEXT NOT NULL, isBuiltIn INTEGER NOT NULL
            )""".trimIndent(),
            """CREATE TABLE IF NOT EXISTS cost_ledger_entries (
                id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, stage TEXT NOT NULL,
                providerName TEXT NOT NULL, modelName TEXT NOT NULL, audioSeconds REAL NOT NULL,
                promptTokens INTEGER NOT NULL, completionTokens INTEGER NOT NULL, estimatedUsd REAL NOT NULL,
                createdAtEpochMs INTEGER NOT NULL,
                FOREIGN KEY(sessionId) REFERENCES sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_cost_ledger_entries_sessionId_createdAtEpochMs ON cost_ledger_entries(sessionId, createdAtEpochMs)",
            """CREATE TABLE IF NOT EXISTS qa_messages (
                id TEXT NOT NULL PRIMARY KEY, sessionIds TEXT NOT NULL, role TEXT NOT NULL,
                contentMarkdown TEXT NOT NULL, citations TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL
            )""".trimIndent(),
            "CREATE INDEX IF NOT EXISTS index_qa_messages_createdAtEpochMs ON qa_messages(createdAtEpochMs)",
        )

        private fun createSearchIndexObjects(connection: SQLiteConnection) {
            connection.execute(FTS_CREATE_SQL)
            connection.execute(SESSIONS_DELETE_TRIGGER_SQL)
        }

        private fun seedBuiltInScenePresets(connection: SQLiteConnection) {
            BuiltInScenePresets.all.map { it.toEntity() }.forEach { entity ->
                connection.prepare(
                    "INSERT OR IGNORE INTO scene_presets " +
                        "(id, name, description, recommendedChannelMode, visionSystemPrompt, " +
                        "summarySystemPrompt, quickTags, isBuiltIn) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { statement ->
                    statement.bindText(1, entity.id)
                    statement.bindText(2, entity.name)
                    statement.bindText(3, entity.description)
                    statement.bindText(4, entity.recommendedChannelMode)
                    statement.bindText(5, entity.visionSystemPrompt)
                    statement.bindText(6, entity.summarySystemPrompt)
                    statement.bindText(7, entity.quickTags)
                    statement.bindBoolean(8, entity.isBuiltIn)
                    statement.step()
                }
            }
        }

        private fun upgradeLegacyBuiltInPrompts(connection: SQLiteConnection) {
            BuiltInScenePresets.all.forEach { preset ->
                val legacyPrompt = BuiltInScenePresets.legacyV1SummaryPrompts[preset.id] ?: return@forEach
                connection.prepare(
                    "UPDATE scene_presets SET summarySystemPrompt = ? " +
                        "WHERE id = ? AND isBuiltIn = 1 AND summarySystemPrompt = ?",
                ).use { statement ->
                    statement.bindText(1, preset.summarySystemPrompt)
                    statement.bindText(2, preset.id)
                    statement.bindText(3, legacyPrompt)
                    statement.step()
                }
            }
        }

        private fun SQLiteConnection.execute(sql: String) {
            prepare(sql).use { it.step() }
        }

        private val CALLBACK = object : Callback() {
            override fun onCreate(connection: SQLiteConnection) {
                createSearchIndexObjects(connection)
                seedBuiltInScenePresets(connection)
            }

            override fun onOpen(connection: SQLiteConnection) {
                upgradeLegacyBuiltInPrompts(connection)
            }
        }

        /** Production entry point: `audframe.db` under the app's database directory. */
        fun create(context: Context): AudFrameDatabase {
            val appContext = context.applicationContext
            val name = appContext.getDatabasePath(DB_NAME).absolutePath
            return Room.databaseBuilder(appContext, AudFrameDatabase::class.java, name)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(MIGRATION_1_2)
                .addCallback(CALLBACK)
                .build()
        }

        /** Test helper for opening a file-backed database directly via the bundled SQLite driver. */
        internal fun createAtPath(path: String): AudFrameDatabase {
            return Room.databaseBuilder(InMemoryContext(), AudFrameDatabase::class.java, path)
                .setDriver(BundledSQLiteDriver())
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2)
                .addCallback(CALLBACK)
                .build()
        }

        /**
         * In-memory database for JVM unit tests. `BundledSQLiteDriver` needs no Android framework,
         * so a minimal [Context] stub is enough to run the real SQLite + FTS5 trigram engine.
         */
        fun createInMemory(context: Context): AudFrameDatabase {
            return Room.inMemoryDatabaseBuilder(context, AudFrameDatabase::class.java)
                .setDriver(BundledSQLiteDriver())
                .setJournalMode(JournalMode.TRUNCATE)
                .addCallback(CALLBACK)
                .build()
        }

        /** Convenience overload for JVM unit tests using a minimal framework context. */
        fun createInMemory(): AudFrameDatabase = createInMemory(InMemoryContext())

        private class InMemoryContext : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): java.io.File = java.io.File(name)
            override fun getSystemService(name: String): Any? = null
        }
    }
}
