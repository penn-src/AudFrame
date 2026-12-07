package com.audframe.core.ai.fake

import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.AsrResponse
import com.audframe.core.ai.contract.AsrSegmentResult
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.LlmCompletionResponse
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.ai.contract.VisionResponse
import com.audframe.core.domain.model.VisionAnalysisResult
import com.audframe.core.domain.qa.AskAudioPromptBuilder

/**
 * Zero-cost deterministic offline fixture clients for UI development, database integration,
 * and automated testing without spending paid BYOK API credits.
 */
class FixtureAiClients : AsrClient, VisionClient, LlmClient {

    override suspend fun analyzePhoto(
        imageFilePath: String,
        systemPrompt: String,
        contextHint: String?,
    ): Result<VisionResponse> = Result.success(
        VisionResponse(
            result = VisionAnalysisResult(
                summary = "手写高数错题：使用拉格朗日中值定理求极限时漏写了连续性验证与负号。",
                extractedMarkdown = "求极限：$\\lim_{x \\to 0} \\frac{e^x - 1 - x}{x^2}$，学生错解在第二行展开时将 $-x$ 误写为 $+x$。",
                extractedTerms = listOf("拉格朗日中值定理", "洛必达法则", "泰勒展开", "闭区间连续"),
                errorDiagnosis = "第二行移项符号抄反，且未说明区间端点连续条件。",
            ),
            usage = TokenUsage(promptTokens = 420, completionTokens = 135),
        ),
    )

    override suspend fun transcribe(
        audioFilePath: String,
        prompt: String,
        languageHint: String?,
    ): Result<AsrResponse> = Result.success(
        AsrResponse(
            segments = listOf(
                AsrSegmentResult(
                    startLocalMs = 0L,
                    endLocalMs = 8_500L,
                    text = "我们来看刚才拍下的这道题，你第二行套用泰勒展开的时候把负号写反了。",
                    confidence = 0.96f,
                ),
                AsrSegmentResult(
                    startLocalMs = 8_500L,
                    endLocalMs = 17_200L,
                    text = "嗯，我看到这里应该保留负 x，然后再用洛必达法则化简分母。",
                    confidence = 0.94f,
                ),
            ),
            audioSeconds = 17.2,
            hasWordOrSegmentTimestamps = true,
        ),
    )

    override suspend fun complete(
        systemPrompt: String,
        userPrompt: String,
        jsonMode: Boolean,
    ): Result<LlmCompletionResponse> = if (systemPrompt.contains(AskAudioPromptBuilder.FIXTURE_MODE_MARKER)) {
        Result.success(
            LlmCompletionResponse(
                content = "这场讲解了泰勒展开时的负号问题 [00:00]，结合照片可以看到第二行的符号错误 [PHOTO#1]；建议先验证连续性，再化简分母 [00:08]。",
                usage = TokenUsage(promptTokens = 680, completionTokens = 86),
            ),
        )
    } else Result.success(
        LlmCompletionResponse(
            content = """
                ## 课堂概览
                本次辅导围绕微积分极限求解与泰勒展开易错符号展开，结合现场拍摄的手写错题进行了逐行纠偏 [00:00](audframe://seek?ms=0)。

                ## 逐题精讲与错因复盘
                - **错因定位**：学生在第二行展开 $\lim_{x \to 0} \frac{e^x - 1 - x}{x^2}$ 时将 $-x$ 误写为 $+x$ [00:08](audframe://seek?ms=8500)。
                - **修正思路**：保留 $-x$ 项后结合洛必达法则化简分母即可得到正确答案 $\frac{1}{2}$。
            """.trimIndent(),
            usage = TokenUsage(promptTokens = 680, completionTokens = 210),
        ),
    )
}
