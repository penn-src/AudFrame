package com.audframe.app.pipeline

import com.audframe.app.audio.ChannelEnergyProfileCodec
import com.audframe.core.ai.contract.AsrResponse
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.audio.DualChannelSpeakerAssigner
import com.audframe.core.domain.audio.SpeakerLabelConfig
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.SessionTitlePolicy
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.pipeline.AdaptiveSummaryPlanner
import com.audframe.core.domain.pipeline.AnchorCitationValidator
import com.audframe.core.domain.pipeline.CostCalculator
import com.audframe.core.domain.pipeline.PipelineProgress
import com.audframe.core.domain.pipeline.SummaryPlan
import com.audframe.core.domain.pipeline.TimeWindowedPromptBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.UUID

/**
 * Four-stage resumable multimodal pipeline (SPEC 4.2) as a pure coroutine DAG over Room.
 *
 * Every atomic node (one photo, one chunk, one note version) is committed the moment it finishes, so a
 * cancelled run leaves a consistent "what is done" snapshot and the next run skips every completed
 * node without touching the AI clients again (zero repeated charge). [CancellationException] is
 * always rethrown untouched.
 */
class SessionPipelineRunner(
    private val database: AudFrameDatabase,
    private val searchIndexSynchronizer: SearchIndexSynchronizer,
    private val clients: PipelineClients,
    private val imagePreparer: VisionImagePreparer = NoOpVisionImagePreparer(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val pricing: PipelinePricing = PipelinePricing(),
    private val modelNames: PipelineModelNames = PipelineModelNames(),
    private val llmMaxContextTokens: Int = 128_000,
    private val languageHint: String? = "zh",
    private val transactionRunner: PipelineTransactionRunner = SequentialTransactionRunner(),
    private val sessionFileLayout: SessionFileLayout? = null,
) {
    /** Optional progress sink; the Worker forwards it to `setProgress`. */
    @Volatile
    var onProgress: ((PipelineProgress) -> Unit)? = null

    // ------------------------------------------------------------------ entry points

    suspend fun runFullPipeline(sessionId: String): PipelineOutcome {
        database.sessionDao().requireById(sessionId)
        database.sessionDao().updateStatus(sessionId, SessionStatus.PROCESSING.name)
        return runStages(sessionId, presetIdOverride = null, summaryOnly = false)
    }

    /** Re-runs only Stage 3 against the already-persisted vision + transcript data. */
    suspend fun runSummaryOnly(sessionId: String, presetIdOverride: String? = null): PipelineOutcome {
        database.sessionDao().requireById(sessionId)
        database.sessionDao().updateStatus(sessionId, SessionStatus.PROCESSING.name)
        return runStages(sessionId, presetIdOverride = presetIdOverride, summaryOnly = true)
    }

    // ------------------------------------------------------------------ orchestration

    private suspend fun runStages(sessionId: String, presetIdOverride: String?, summaryOnly: Boolean): PipelineOutcome {
        val chunks = database.audioChunkDao().getBySession(sessionId).map { it.toDomain() }
        val anchors = database.mediaAnchorDao().getBySession(sessionId).map { it.toDomain() }
        val pendingPhotos = anchors.filter { it.type == AnchorType.PHOTO && it.visionStatus != StepStatus.COMPLETED }
        val pendingChunks = chunks.filter { it.asrStatus != StepStatus.COMPLETED && it.asrStatus != StepStatus.SKIPPED_SILENCE }
        val totalUnits = if (summaryOnly) 1 else pendingPhotos.size + pendingChunks.size + 1
        val tracker = ProgressTracker(totalUnits)

        try {
            if (!summaryOnly) {
                runVisionStage(sessionId, anchors, pendingPhotos, tracker)
                runAsrStage(sessionId, chunks, tracker)
            }
            runSummaryStage(sessionId, presetIdOverride, tracker)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val session = database.sessionDao().requireById(sessionId)
                val restoredStatus = if (session.activeNoteId != null) SessionStatus.COMPLETED else SessionStatus.RECORDED
                database.sessionDao().updateStatus(sessionId, restoredStatus.name)
            }
            throw e
        } catch (e: AiClientException) {
            return handleAiFailure(sessionId, e)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            markSessionFailed(sessionId)
            return PipelineOutcome.Failed(AiClientException.sanitize(e.message ?: "Pipeline failed"))
        }
        return PipelineOutcome.Completed
    }

    private suspend fun handleAiFailure(sessionId: String, error: AiClientException): PipelineOutcome = when (error.errorType) {
        AiErrorType.RETRYABLE_RATE_LIMIT, AiErrorType.RETRYABLE_SERVER, AiErrorType.RETRYABLE_NETWORK -> {
            // Keep every completed node cached; the Worker will retry and resume from them.
            database.sessionDao().updateStatus(sessionId, SessionStatus.RECORDED.name)
            PipelineOutcome.Retryable(error.safeMessage)
        }
        else -> {
            markSessionFailed(sessionId)
            PipelineOutcome.Failed(error.safeMessage)
        }
    }

    private suspend fun markSessionFailed(sessionId: String) {
        runCatching { database.sessionDao().updateStatus(sessionId, SessionStatus.FAILED.name) }
            .onFailure { if (it is CancellationException) throw it }
    }
    // ------------------------------------------------------------------ Stage 1: Vision

    /** Vision pre-pass, concurrency pool of 3. Each photo commits atomically the moment it finishes. */
    private suspend fun runVisionStage(
        sessionId: String,
        allAnchors: List<MediaAnchor>,
        pendingAnchors: List<MediaAnchor>,
        tracker: ProgressTracker,
    ) {
        if (pendingAnchors.isEmpty()) return
        tracker.emit(PipelineStage.VISION, PipelineMessageKeys.VISION)
        val photos = pendingAnchors.filter { it.type == AnchorType.PHOTO }
        val burstSizes = allAnchors.filter { it.type == AnchorType.PHOTO }.groupingBy { it.burstGroupId }.eachCount()
        val semaphore = Semaphore(VISION_CONCURRENCY)
        val failures = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        coroutineScope {
            photos.map { anchor ->
                async {
                    semaphore.withPermit {
                        try {
                            processPhoto(sessionId, anchor, burstSizes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            // One failing photo must never abort the siblings still in flight; it is
                            // recorded as FAILED and surfaced once the whole stage has drained.
                            failures += e
                        }
                        tracker.increment(PipelineStage.VISION, PipelineMessageKeys.VISION)
                    }
                }
            }.awaitAll()
        }
        // Prioritize non-retryable failures once every sibling has drained so permanent errors aren't masked by timeouts.
        selectPrimaryVisionFailure(failures)?.let { throw it }
    }

    private fun selectPrimaryVisionFailure(failures: List<Throwable>): Throwable? {
        if (failures.isEmpty()) return null
        return failures.firstOrNull { !isRetryableVisionError(it) } ?: failures.first()
    }

    private fun isRetryableVisionError(error: Throwable): Boolean =
        error is AiClientException && (
            error.errorType == AiErrorType.RETRYABLE_RATE_LIMIT ||
                error.errorType == AiErrorType.RETRYABLE_SERVER ||
                error.errorType == AiErrorType.RETRYABLE_NETWORK
            )

    private suspend fun processPhoto(sessionId: String, anchor: MediaAnchor, burstSizes: Map<String?, Int>) {
        var tempPath: String? = null
        // Mark RUNNING so a crash mid-flight is distinguishable from a stale PENDING (both are re-run).
        updateAnchorStatus(anchor.id, StepStatus.RUNNING)
        try {
            tempPath = imagePreparer.prepare(resolveSessionPath(sessionId, anchor.photoRelativePath.orEmpty()))
            val hint = buildVisionContextHint(anchor, burstSizes)
            val response = clients.vision.analyzePhoto(tempPath, visionSystemPromptFor(anchor), hint).getOrThrow()
            val completed = anchor.copy(visionStatus = StepStatus.COMPLETED, visionResult = response.result)
            // Atomic per-photo commit: Room row + ledger + FTS index.
            database.mediaAnchorDao().update(completed.toEntity())
            recordLedger(sessionId, PipelineStage.VISION, modelNames.visionProvider, modelNames.vision, usage = response.usage)
            searchIndexSynchronizer.indexMediaAnchor(completed)
        } catch (e: CancellationException) {
            // Roll back the in-flight marker so the resume run treats it as pending again. The DAO
            // call must run under NonCancellable, otherwise the cancelled scope aborts the rollback.
            withContext(NonCancellable) { updateAnchorStatus(anchor.id, StepStatus.PENDING) }
            throw e
        } catch (e: Throwable) {
            updateAnchorStatus(anchor.id, StepStatus.FAILED)
            throw e
        } finally {
            tempPath?.let { imagePreparer.cleanup(it) }
        }
    }

    private suspend fun visionSystemPromptFor(anchor: MediaAnchor): String =
        database.scenePresetDao().getById(anchor.sessionId.let { database.sessionDao().requireById(it).scenePresetId })
            ?.toDomain()?.visionSystemPrompt?.trim().orEmpty()
            .ifBlank { DEFAULT_VISION_SYSTEM_PROMPT }

    /** Burst photos get `连拍第 i/n 张` plus the user tag / note as context. */
    internal suspend fun buildVisionContextHint(anchor: MediaAnchor, burstSizes: Map<String?, Int>): String? {
        val parts = mutableListOf<String>()
        anchor.burstGroupId?.takeIf { (burstSizes[it] ?: 0) > 1 }?.let { group ->
            val siblings = database.mediaAnchorDao().getBySession(anchor.sessionId)
                .filter { it.burstGroupId == group }
                .sortedWith(compareBy({ it.offsetMs }, { it.id }))
            val index = siblings.indexOfFirst { it.id == anchor.id } + 1
            if (index > 0) parts += "连拍第 $index/${siblings.size} 张"
        }
        anchor.tag?.takeIf(String::isNotBlank)?.let { parts += "用户标签: $it" }
        anchor.userNote?.takeIf(String::isNotBlank)?.let { parts += "用户短注: $it" }
        return if (parts.isEmpty()) null else parts.joinToString("；")
    }

    /** Partial status update that never deletes the row (ON DELETE CASCADE safety). */
    private suspend fun updateAnchorStatus(anchorId: String, status: StepStatus) {
        val current = database.mediaAnchorDao().getById(anchorId)?.toDomain() ?: return
        database.mediaAnchorDao().update(current.copy(visionStatus = status).toEntity())
    }

    // ------------------------------------------------------------------ Stage 2: ASR

    /** ASR over speech chunks, pool of 2, ordered by chunk index; silent chunks are skipped with zero API calls. */
    private suspend fun runAsrStage(sessionId: String, chunks: List<AudioChunk>, tracker: ProgressTracker) {
        val candidates = chunks.sortedBy { it.chunkIndex }.filter { it.asrStatus != StepStatus.COMPLETED && it.asrStatus != StepStatus.SKIPPED_SILENCE }
        if (candidates.isEmpty()) return
        tracker.emit(PipelineStage.ASR, PipelineMessageKeys.ASR)

        // Silent chunks never reach the ASR client; commit them first so resume sees them as done.
        candidates.filter { !it.hasSpeech }.forEach { chunk ->
            database.audioChunkDao().update(chunk.copy(asrStatus = StepStatus.SKIPPED_SILENCE).toEntity())
            tracker.increment(PipelineStage.ASR, PipelineMessageKeys.ASR)
        }

        val speechChunks = candidates.filter { it.hasSpeech }
        if (speechChunks.isEmpty()) return
        val session = database.sessionDao().requireById(sessionId).toDomain()
        val anchors = database.mediaAnchorDao().getBySession(sessionId).map { it.toDomain() }
        val speakerLabels = speakerLabelsFor(session.channelMode)

        val semaphore = Semaphore(ASR_CONCURRENCY)
        coroutineScope {
            speechChunks.map { chunk ->
                async {
                    semaphore.withPermit {
                        processChunk(session, chunk, anchors, speakerLabels)
                        tracker.increment(PipelineStage.ASR, PipelineMessageKeys.ASR)
                    }
                }
            }.awaitAll()
        }
        // Full-text index refresh after the stage (each chunk is already committed atomically).
        searchIndexSynchronizer.indexTranscriptSegments(sessionId, database.transcriptSegmentDao().getBySession(sessionId).map { it.toDomain() })
    }

    private fun resolveSessionPath(sessionId: String, storedPath: String): String {
        if (storedPath.isNotEmpty() && File(storedPath).isAbsolute) return storedPath
        return sessionFileLayout?.let { File(it.sessionDir(sessionId), storedPath).absolutePath } ?: storedPath
    }

    private fun speakerLabelsFor(mode: ChannelMode): SpeakerLabelConfig? =
        if (mode == ChannelMode.STEREO_ENERGY_DIARIZATION) SpeakerLabelConfig(leftLabel = "老师", rightLabel = "学生") else null

    private suspend fun processChunk(
        session: com.audframe.core.domain.model.RecordingSession,
        chunk: AudioChunk,
        anchors: List<MediaAnchor>,
        speakerLabels: SpeakerLabelConfig?,
    ) {
        database.audioChunkDao().update(chunk.copy(asrStatus = StepStatus.RUNNING).toEntity())
        try {
            val prompt = buildAsrPrompt(chunk, anchors)
            val response = clients.asr.transcribe(resolveSessionPath(session.id, chunk.filePath), prompt, languageHint).getOrThrow()
            commitTranscript(session, chunk, response, speakerLabels)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                database.audioChunkDao().update(chunk.copy(asrStatus = StepStatus.PENDING).toEntity())
            }
            throw e
        } catch (e: Throwable) {
            database.audioChunkDao().update(chunk.copy(asrStatus = StepStatus.FAILED, asrError = AiClientException.sanitize(e.message ?: "ASR failed")).toEntity())
            throw e
        }
    }

    /** `TimeWindowedPromptBuilder` with ±5 min visual terms + the tail of the latest completed predecessor. */
    private suspend fun buildAsrPrompt(chunk: AudioChunk, anchors: List<MediaAnchor>): String {
        val predecessor = database.audioChunkDao().getBySession(chunk.sessionId)
            .map { it.toDomain() }
            .filter { it.chunkIndex < chunk.chunkIndex && it.asrStatus == StepStatus.COMPLETED }
            .maxByOrNull { it.chunkIndex }
        val tail = predecessor?.let { pred ->
            database.transcriptSegmentDao().getByChunk(pred.id)
                .sortedBy { it.startSessionMs }
                .takeLast(2)
                .joinToString("") { it.text }
        }
        return TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = chunk.startSessionMs,
            chunkEndMs = chunk.endSessionMs,
            anchors = anchors,
            previousTranscriptTail = tail,
        )
    }

    /**
     * Maps ASR local timestamps onto the authoritative session timeline (`chunk.startSessionMs + localMs`,
     * clamped to `[chunk.startSessionMs, chunk.endSessionMs]`), assigns dual-channel speaker labels and
     * commits the chunk atomically: replace segments + `asrStatus = COMPLETED` + ledger entry.
     */
    private suspend fun commitTranscript(
        session: com.audframe.core.domain.model.RecordingSession,
        chunk: AudioChunk,
        response: AsrResponse,
        speakerLabels: SpeakerLabelConfig?,
    ) {
        val chunkStart = chunk.startSessionMs
        val chunkEnd = chunk.endSessionMs
        val energyProfile = if (speakerLabels != null && chunk.channelEnergyProfilePath != null) {
            ChannelEnergyProfileCodec.readProfile(File(resolveSessionPath(session.id, chunk.channelEnergyProfilePath.orEmpty())))
        } else {
            emptyList()
        }

        val segments = if (response.hasWordOrSegmentTimestamps && response.segments.isNotEmpty()) {
            response.segments.mapIndexed { index, seg ->
                val start = (chunkStart + seg.startLocalMs).coerceIn(chunkStart, chunkEnd)
                val end = (chunkStart + seg.endLocalMs).coerceIn(start, chunkEnd)
                TranscriptSegment(
                    id = "${chunk.id}:$index:${start}",
                    sessionId = session.id,
                    chunkId = chunk.id,
                    startSessionMs = start,
                    endSessionMs = end,
                    speakerLabel = assignSpeaker(energyProfile, seg.startLocalMs, seg.endLocalMs, speakerLabels),
                    text = seg.text,
                    confidence = seg.confidence,
                )
            }
        } else {
            // Timestamp-less fallback: the whole chunk maps to one segment spanning the authoritative range.
            val text = response.segments.joinToString("") { it.text }.trim()
            listOf(
                TranscriptSegment(
                    id = "${chunk.id}:0:$chunkStart",
                    sessionId = session.id,
                    chunkId = chunk.id,
                    startSessionMs = chunkStart,
                    endSessionMs = chunkEnd,
                    speakerLabel = assignSpeaker(energyProfile, 0L, chunk.actualDurationMs, speakerLabels),
                    text = text,
                ),
            )
        }

        transactionRunner.inTransaction {
            database.transcriptSegmentDao().deleteByChunk(chunk.id)
            database.transcriptSegmentDao().insertOrIgnoreAll(segments.map { it.toEntity() })
            database.audioChunkDao().update(chunk.copy(asrStatus = StepStatus.COMPLETED, asrError = null).toEntity())
        }
        recordLedger(
            sessionId = session.id,
            stage = PipelineStage.ASR,
            providerName = modelNames.asrProvider,
            modelName = modelNames.asr,
            audioSeconds = response.audioSeconds.takeIf { it > 0.0 } ?: (chunk.actualDurationMs / 1_000.0),
        )
    }

    private fun assignSpeaker(
        energyProfile: List<com.audframe.core.domain.audio.ChannelEnergySample>,
        localStartMs: Long,
        localEndMs: Long,
        labels: SpeakerLabelConfig?,
    ): String? {
        if (labels == null || energyProfile.isEmpty()) return null
        return DualChannelSpeakerAssigner.assignSpeaker(energyProfile, localStartMs, localEndMs, labels = labels).label
    }
    // ------------------------------------------------------------------ Stage 3: Adaptive Summary

    private suspend fun runSummaryStage(sessionId: String, presetIdOverride: String?, tracker: ProgressTracker) {
        tracker.emit(PipelineStage.SUMMARY_REDUCE, PipelineMessageKeys.SUMMARY)
        val session = database.sessionDao().requireById(sessionId).toDomain()
        val presetId = presetIdOverride ?: session.scenePresetId
        val preset = database.scenePresetDao().getById(presetId)?.toDomain()
            ?: database.scenePresetDao().getById(session.scenePresetId)?.toDomain()
            ?: ScenePreset(
                id = presetId,
                name = presetId,
                description = "",
                recommendedChannelMode = ChannelMode.MONO,
                visionSystemPrompt = "",
                summarySystemPrompt = DEFAULT_SUMMARY_SYSTEM_PROMPT,
                quickTags = emptyList(),
            )
        val segments = database.transcriptSegmentDao().getBySession(sessionId).map { it.toDomain() }
        val anchors = database.mediaAnchorDao().getBySession(sessionId).map { it.toDomain() }
        val totalDurationMs = database.audioChunkDao().totalDurationMs(sessionId)

        val hasResolvedPhotos = anchors.any {
            it.type == AnchorType.PHOTO && it.visionStatus == StepStatus.COMPLETED && it.visionResult != null
        }
        val hasBookmarks = anchors.any { it.type == AnchorType.BOOKMARK }
        val transcriptCharCount = segments.sumOf { it.text.trim().length }
        val isShortTranscript = transcriptCharCount < SHORT_TRANSCRIPT_CHAR_THRESHOLD && !hasResolvedPhotos

        val basePresetPrompt = preset.summarySystemPrompt.trim().ifBlank { DEFAULT_SUMMARY_SYSTEM_PROMPT }
        val effectiveSummaryPrompt = buildEffectiveSummarySystemPrompt(
            presetPrompt = basePresetPrompt,
            hasResolvedPhotos = hasResolvedPhotos,
            isShortTranscript = isShortTranscript,
        )

        val plan = AdaptiveSummaryPlanner.plan(segments, anchors, llmMaxContextTokens)
        val rawMarkdown = when (plan) {
            is SummaryPlan.SinglePass -> {
                val userPrompt = summaryUserPrompt(
                    document = plan.document,
                    hasResolvedPhotos = hasResolvedPhotos,
                    hasBookmarks = hasBookmarks,
                    isShortTranscript = isShortTranscript,
                )
                val response = clients.llm.complete(effectiveSummaryPrompt, userPrompt, jsonMode = false).getOrThrow()
                recordLedger(sessionId, PipelineStage.SUMMARY_REDUCE, modelNames.llmProvider, modelNames.llm, usage = response.usage)
                response.content
            }
            is SummaryPlan.RollingMapReduce -> {
                val mapOutputs = plan.blocks.mapIndexed { index, block ->
                    tracker.emit(PipelineStage.SUMMARY_MAP, PipelineMessageKeys.SUMMARY_MAP)
                    val response = clients.llm.complete(mapSystemPrompt(basePresetPrompt), block.text, jsonMode = true).getOrThrow()
                    recordLedger(sessionId, PipelineStage.SUMMARY_MAP, modelNames.llmProvider, modelNames.llm, usage = response.usage)
                    "## 片段 ${index + 1}/${plan.blocks.size}（${formatBlockRange(block.startMs, block.endMs)}）\n${response.content}"
                }
                tracker.emit(PipelineStage.SUMMARY_REDUCE, PipelineMessageKeys.SUMMARY)
                val response = clients.llm.complete(
                    reduceSystemPrompt(effectiveSummaryPrompt, hasResolvedPhotos),
                    reduceUserPrompt(mapOutputs),
                    jsonMode = false,
                ).getOrThrow()
                recordLedger(sessionId, PipelineStage.SUMMARY_REDUCE, modelNames.llmProvider, modelNames.llm, usage = response.usage)
                response.content
            }
        }

        val validated = AnchorCitationValidator.validate(
            markdown = rawMarkdown,
            validPhotoAnchors = anchors.filter { it.type == AnchorType.PHOTO },
            totalDurationMs = totalDurationMs,
        )
        val latest = database.sessionDao().requireById(sessionId)
        val suggestedTitle = SessionTitlePolicy.extractSuggestedTitle(validated.markdownBody, latest.title)
        val shouldAutoRename = SessionTitlePolicy.isAutoGeneratedTitle(latest.title) &&
            suggestedTitle.isNotBlank() &&
            suggestedTitle != latest.title
        val note = NoteDocument(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            presetId = preset.id,
            modelUsed = modelNames.llm,
            createdAtEpochMs = clock(),
            suggestedTitle = suggestedTitle,
            markdownBody = validated.markdownBody,
            citations = validated.citations,
        )
        // New immutable version; previous versions are preserved. Active pointer + status in one go.
        database.noteDocumentDao().upsert(note.toEntity())
        database.sessionDao().upsert(
            latest.copy(
                title = if (shouldAutoRename) suggestedTitle else latest.title,
                activeNoteId = note.id,
                status = SessionStatus.COMPLETED.name,
            ),
        )
        if (shouldAutoRename) {
            searchIndexSynchronizer.indexSessionTitle(sessionId, suggestedTitle)
        }
        searchIndexSynchronizer.indexNoteDocument(note)
        tracker.increment(PipelineStage.SUMMARY_REDUCE, PipelineMessageKeys.SUMMARY)
    }

    internal fun buildEffectiveSummarySystemPrompt(
        presetPrompt: String,
        hasResolvedPhotos: Boolean,
        isShortTranscript: Boolean,
    ): String {
        val base = presetPrompt.trim().ifBlank { DEFAULT_SUMMARY_SYSTEM_PROMPT }
        val rules = buildList {
            add(
                "1. 精准首行标题：第一行必须输出 `# <6~16字具体内容标题>`，直接概括内容主题；" +
                    "严禁使用“结构化纪要”“会议纪要”“课堂纪要”“临时版”“最小纪要”等泛化标题。",
            )
            if (isShortTranscript) {
                add(
                    "2. 动态信息密度自适应：当前录音内容较短，首行标题后仅输出 1~3 句简洁明了的摘要（最多附 1 个 `[MM:SS]`），" +
                        "严禁强行套用多级大纲、严禁凑字数、严禁列“待补充”。",
                )
            } else {
                add("2. 动态信息密度自适应：根据实际内容充实度组织结构与篇幅，言之有物，禁止空话凑字数。")
            }
            if (hasResolvedPhotos) {
                add(
                    "3. 零系统废话：直接输出纪要正文。严禁输出“记录范围说明”“材料不完整”“信息不足”“暂定/临时版”“未提供照片/打点”等元描述。",
                )
            } else {
                add(
                    "3. 零系统废话：直接输出纪要正文。严禁输出“记录范围说明”“材料不完整”“信息不足”“暂定/临时版”等元描述。",
                )
            }
            add(
                "4. 提炼归纳，禁止复读原话：所有主题归纳与要点必须经过抽象概括，" +
                    "严禁在要点下附带“原声引用：……”或大段照抄逐字稿原文；只需在关键论点末尾附轻量 `[MM:SS]` 方便跳转，同一时间点不要重复堆砌。",
            )
            add(
                "5. 手机竖屏排版：禁止使用 Markdown 宽表格（改用二级标题 + 加粗关键词 + 紧凑列表）；" +
                    "无内容的章节直接省略，绝不写“暂无/未提及”。",
            )
            if (hasResolvedPhotos) {
                add("6. 图像锚点引用：可引用上下文已提供的 `[PHOTO#锚点ID]` 辅助说明，严禁编造未提供的锚点。")
            }
        }
        return "$base\n\n【统一写作纪律】\n${rules.joinToString("\n")}"
    }

    internal fun summaryUserPrompt(
        document: String,
        hasResolvedPhotos: Boolean,
        hasBookmarks: Boolean,
        isShortTranscript: Boolean,
    ): String {
        val header = when {
            hasResolvedPhotos && hasBookmarks ->
                "以下是这场录音的时间对齐多模态记录（逐字稿 + 照片摘要 + 打点）。请按要求提炼纪要，引用原声用 `[MM:SS]` 或 `[H:MM:SS]`，引用已提供的照片用 `[PHOTO#锚点ID]`："
            hasResolvedPhotos ->
                "以下是这场录音的时间对齐多模态记录（逐字稿 + 照片摘要）。请按要求提炼纪要，引用原声用 `[MM:SS]` 或 `[H:MM:SS]`，引用已提供的照片用 `[PHOTO#锚点ID]`："
            hasBookmarks ->
                "以下是这段录音的带时间戳逐字稿与打点记录，请按要求提炼纪要（关键结论末尾附 `[MM:SS]` 即可）："
            isShortTranscript ->
                "以下是这段较短录音的带时间戳逐字稿，请按要求仅输出首行标题与 1~3 句简洁摘要（最多附 1 个 `[MM:SS]`）："
            else ->
                "以下是这段录音的带时间戳逐字稿，请按要求提炼纪要（关键结论末尾附 `[MM:SS]` 即可）："
        }
        return "$header\n\n$document"
    }

    private fun mapSystemPrompt(basePresetPrompt: String): String =
        basePresetPrompt + "\n\n你正在处理超长录音的一个片段。只输出 JSON 对象：{\"outline\": string, " +
            "\"keyPoints\": string[], \"decisions\": string[], \"openQuestions\": string[]}，所有要点尽量附带 [MM:SS] 时间戳。"

    internal fun reduceSystemPrompt(effectiveSummaryPrompt: String, hasResolvedPhotos: Boolean): String =
        if (hasResolvedPhotos) {
            effectiveSummaryPrompt + "\n\n下面是同一录音按时间顺序的分段纪要（Map 输出）。请合并为一份全局连贯的纪要：" +
                "去重、统一术语、保留关键 [MM:SS] 与 [PHOTO#ID] 引用。直接输出 Markdown。"
        } else {
            effectiveSummaryPrompt + "\n\n下面是同一录音按时间顺序的分段纪要（Map 输出）。请合并为一份全局连贯的纪要：" +
                "去重、统一术语、保留关键 [MM:SS] 引用。直接输出 Markdown。"
        }

    private fun reduceUserPrompt(mapOutputs: List<String>): String = mapOutputs.joinToString("\n\n")

    private fun formatBlockRange(startMs: Long, endMs: Long): String {
        fun fmt(ms: Long): String {
            val s = ms / 1_000
            return "%02d:%02d".format(s / 60, s % 60)
        }
        return "${fmt(startMs)}–${fmt(endMs)}"
    }

    /** First markdown heading, else first non-blank line (<= 40 chars), else the session title. */
    internal fun deriveTitle(markdown: String, fallback: String): String {
        val heading = markdown.lineSequence().map(String::trim).firstOrNull { it.startsWith("#") }
            ?.removePrefix("#")?.trim()?.takeIf(String::isNotEmpty)
        val line = markdown.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() && !it.startsWith("[") }
        return (heading ?: line ?: fallback).take(40)
    }

    // ------------------------------------------------------------------ ledger + progress

    private suspend fun recordLedger(
        sessionId: String,
        stage: PipelineStage,
        providerName: String,
        modelName: String,
        usage: TokenUsage? = null,
        audioSeconds: Double = 0.0,
    ) {
        val usd = when (stage) {
            PipelineStage.VISION -> CostCalculator.estimateUsd(
                promptTokens = usage?.promptTokens ?: 0L, completionTokens = usage?.completionTokens ?: 0L,
                inputUsdPerMillionTokens = pricing.visionInputUsdPerMillion, outputUsdPerMillionTokens = pricing.visionOutputUsdPerMillion,
            )
            PipelineStage.ASR -> CostCalculator.estimateUsd(audioSeconds = audioSeconds, audioUsdPerMinute = pricing.asrAudioUsdPerMinute)
            else -> CostCalculator.estimateUsd(
                promptTokens = usage?.promptTokens ?: 0L, completionTokens = usage?.completionTokens ?: 0L,
                inputUsdPerMillionTokens = pricing.llmInputUsdPerMillion, outputUsdPerMillionTokens = pricing.llmOutputUsdPerMillion,
            )
        }
        database.costLedgerDao().insertOrThrow(
            CostLedgerEntry(
                id = UUID.randomUUID().toString(), sessionId = sessionId, stage = stage,
                providerName = providerName, modelName = modelName,
                audioSeconds = audioSeconds, promptTokens = usage?.promptTokens ?: 0L, completionTokens = usage?.completionTokens ?: 0L,
                estimatedUsd = usd, createdAtEpochMs = clock(),
            ).toEntity(),
        )
    }

    /** Monotonic progress; thread-safe because stages may complete concurrently. */
    private inner class ProgressTracker(private val totalUnits: Int) {
        private var completed = 0
        private val lock = Any()

        fun emit(stage: PipelineStage, messageKey: String) = publish(stage, messageKey)

        fun increment(stage: PipelineStage, messageKey: String) {
            synchronized(lock) { completed++ }
            publish(stage, messageKey)
        }

        private fun publish(stage: PipelineStage, messageKey: String) {
            val snapshot = synchronized(lock) { completed }
            onProgress?.invoke(PipelineProgress(stage, snapshot, totalUnits, messageKey))
        }
    }

    private companion object {
        const val VISION_CONCURRENCY = 3
        const val ASR_CONCURRENCY = 2
        const val SHORT_TRANSCRIPT_CHAR_THRESHOLD = 120
        const val DEFAULT_VISION_SYSTEM_PROMPT =
            "Extract visible titles, key text, formulas, diagrams, tables, and important highlights from this photo accurately and concisely."
        const val DEFAULT_SUMMARY_SYSTEM_PROMPT =
            "请根据录音逐字稿提炼结构化纪要，保留关键结论、要点与待办，并在关键处附轻量 [MM:SS] 时间戳。"
    }
}
