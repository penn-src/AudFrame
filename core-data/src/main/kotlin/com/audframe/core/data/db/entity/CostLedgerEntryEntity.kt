package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** One real cost line of a paid pipeline run. */
@Entity(
    tableName = "cost_ledger_entries",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId", "createdAtEpochMs"])],
)
data class CostLedgerEntryEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val stage: String,
    val providerName: String,
    val modelName: String,
    val audioSeconds: Double,
    val promptTokens: Long,
    val completionTokens: Long,
    val estimatedUsd: Double,
    val createdAtEpochMs: Long,
)
