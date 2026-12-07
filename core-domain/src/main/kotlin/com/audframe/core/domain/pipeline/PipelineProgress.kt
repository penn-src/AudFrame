package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.PipelineStage

/**
 * Coarse stage-level progress emitted by the pipeline runner. [messageKey] is a stable string
 * resource key (resolved to UI text in `:app`) so the domain layer stays Android-free.
 */
data class PipelineProgress(
    val stage: PipelineStage,
    val completedUnits: Int,
    val totalUnits: Int,
    val messageKey: String,
)
