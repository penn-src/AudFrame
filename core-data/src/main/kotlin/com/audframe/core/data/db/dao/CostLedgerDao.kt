package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Aggregate of the ledger rows matched by a [CostLedgerDao] summary query. */
data class CostLedgerSummary(
    val totalEstimatedUsd: Double,
    val totalPromptTokens: Long,
    val totalCompletionTokens: Long,
    val totalAudioSeconds: Double,
    val entryCount: Int,
)

@Dao
interface CostLedgerDao {
    @Query("SELECT * FROM cost_ledger_entries WHERE sessionId = :sessionId ORDER BY createdAtEpochMs ASC, id ASC")
    suspend fun getBySession(sessionId: String): List<CostLedgerEntryEntity>

    @Query("SELECT * FROM cost_ledger_entries WHERE sessionId = :sessionId ORDER BY createdAtEpochMs ASC, id ASC")
    fun observeBySession(sessionId: String): Flow<List<CostLedgerEntryEntity>>

    @Query("SELECT * FROM cost_ledger_entries WHERE id = :entryId")
    suspend fun getById(entryId: String): CostLedgerEntryEntity?

    /** Reactive full ledger; the billing dashboard re-aggregates on every pipeline / Ask-the-Audio write. */
    @Query("SELECT * FROM cost_ledger_entries ORDER BY createdAtEpochMs ASC, id ASC")
    fun observeAll(): Flow<List<CostLedgerEntryEntity>>

    /** Reactive half-open range `[fromEpochMs, toEpochMs)`, used by the "this month" filter. */
    @Query("SELECT * FROM cost_ledger_entries WHERE createdAtEpochMs >= :fromEpochMs AND createdAtEpochMs < :toEpochMs ORDER BY createdAtEpochMs ASC, id ASC")
    fun observeInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<CostLedgerEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOrThrow(entity: CostLedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOrThrowAll(entities: List<CostLedgerEntryEntity>)

    @Update(entity = CostLedgerEntryEntity::class)
    suspend fun update(entity: CostLedgerEntryEntity)

    @Query("DELETE FROM cost_ledger_entries WHERE id = :entryId")
    suspend fun deleteById(entryId: String): Int

    @Query("DELETE FROM cost_ledger_entries WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String): Int

    @Query(
        "SELECT COALESCE(SUM(estimatedUsd), 0.0) AS totalEstimatedUsd, " +
            "COALESCE(SUM(promptTokens), 0) AS totalPromptTokens, " +
            "COALESCE(SUM(completionTokens), 0) AS totalCompletionTokens, " +
            "COALESCE(SUM(audioSeconds), 0.0) AS totalAudioSeconds, COUNT(*) AS entryCount " +
            "FROM cost_ledger_entries WHERE sessionId = :sessionId",
    )
    suspend fun summaryBySession(sessionId: String): CostLedgerSummary

    @Query(
        "SELECT COALESCE(SUM(estimatedUsd), 0.0) AS totalEstimatedUsd, " +
            "COALESCE(SUM(promptTokens), 0) AS totalPromptTokens, " +
            "COALESCE(SUM(completionTokens), 0) AS totalCompletionTokens, " +
            "COALESCE(SUM(audioSeconds), 0.0) AS totalAudioSeconds, COUNT(*) AS entryCount " +
            "FROM cost_ledger_entries " +
            "WHERE createdAtEpochMs >= :fromEpochMs AND createdAtEpochMs < :toEpochMs",
    )
    suspend fun summaryInRange(fromEpochMs: Long, toEpochMs: Long): CostLedgerSummary

    @Query(
        "SELECT COALESCE(SUM(estimatedUsd), 0.0) AS totalEstimatedUsd, " +
            "COALESCE(SUM(completionTokens), 0) AS totalCompletionTokens, " +
            "COALESCE(SUM(promptTokens), 0) AS totalPromptTokens, " +
            "COALESCE(SUM(audioSeconds), 0.0) AS totalAudioSeconds, COUNT(*) AS entryCount " +
            "FROM cost_ledger_entries",
    )
    suspend fun summaryAll(): CostLedgerSummary
}
