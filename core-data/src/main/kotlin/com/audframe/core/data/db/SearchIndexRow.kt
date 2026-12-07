package com.audframe.core.data.db

/** A row projected from the FTS5 virtual table `search_index_fts`. */
data class SearchIndexRow(
    val sessionId: String,
    val sourceType: String,
    val targetId: String,
    val offsetMs: Long,
    val content: String,
)
