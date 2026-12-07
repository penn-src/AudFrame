package com.audframe.core.data.db

import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.ScenePreset

/** Product-defined defaults seeded on fresh install and preserved on upgrades. */
object BuiltInScenePresets {
    /**
     * Exact v1 English summary prompts kept solely for surgical in-place upgrades of
     * unmodified built-in presets on existing installations.
     */
    val legacyV1SummaryPrompts: Map<String, String> = mapOf(
        "tutoring" to "Create a lesson overview, question-by-question explanation with image evidence, a formula and method list, and practice recommendations.",
        "lecture" to "Create a course outline, explain core concepts and derivations with board evidence, list emphasized exam topics, and note follow-up questions.",
        "meeting" to "Summarize decisions, discussion threads and disagreements, action items with owners and deadlines, risks, and unresolved decisions.",
        "interview" to "Capture core insights and memorable quotations, organize viewpoints by theme, and provide an index of important facts and details.",
    )

    val all: List<ScenePreset> = listOf(
        ScenePreset(
            id = "tutoring",
            name = "家教 / 辅导",
            description = "推荐外接双声道麦区分师生；关注题目、手写步骤与批注错因。",
            recommendedChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
            visionSystemPrompt = "Read the original problem, LaTeX formulas, handwritten student work, red-pen corrections, and likely misconceptions.",
            summarySystemPrompt = """
                你是专业学科辅导纪要助手，请以适合手机竖屏阅读的简洁中文提炼归纳（绝不照抄原话，不画宽表格，无内容的章节直接省略）：
                - `## 课堂概要`：2~3 句概括本节核心内容与学生掌握度。
                - `## 知识点与解题思路`：按题型或知识点客观提炼方法、公式与关键步骤，关键转折处仅附轻量 `[MM:SS]`。
                - `## 薄弱点与易错提醒`：归纳暴露的错因与注意事项（无则省略）。
                - `## 课后练习与复盘`：使用 `- [ ]` 待办列表列出练习与巩固任务（无则省略）。
            """.trimIndent(),
            quickTags = listOf("错题", "板书", "考点", "重点"),
        ),
        ScenePreset(
            id = "lecture",
            name = "上课 / 听讲",
            description = "单声道高灵敏收音；关注 PPT 层级、黑板推导与重点标记。",
            recommendedChannelMode = ChannelMode.MONO,
            visionSystemPrompt = "Read slide headings, board derivations, diagrams, definitions, and marked key points in their visual hierarchy.",
            summarySystemPrompt = """
                你是严谨的课程听讲纪要助手，请以适合手机竖屏阅读的简洁中文提炼归纳（绝不照抄原话，不画宽表格，无内容的章节直接省略）：
                - `## 课程概要`：2~3 句概括本讲主题与知识脉络。
                - `## 核心概念与推导`：按逻辑层次提炼定义、定理、公式与推导要点，关键处附轻量 `[MM:SS]`。
                - `## 考点与重点`：汇总讲师反复强调的核心结论与易考方向（无则省略）。
                - `## 待梳理问题`：记录尚未展开或需课后查证的疑问（无则省略）。
            """.trimIndent(),
            quickTags = listOf("板书", "公式", "考点", "重点"),
        ),
        ScenePreset(
            id = "meeting",
            name = "会议 / 讨论",
            description = "单声道远场收音；关注白板架构、表格、甘特图与待办。",
            recommendedChannelMode = ChannelMode.MONO,
            visionSystemPrompt = "Extract whiteboard architecture, tables, timelines, owners, due dates, risks, and decision markers.",
            summarySystemPrompt = """
                你是高效的会议纪要助手，请以适合手机竖屏阅读的简洁中文提炼归纳（绝不记流水账或照抄原话，不画宽表格，无内容的章节直接省略）：
                - `## 会议结论`：结论先行，用紧凑条目概括已达成的一致意见。
                - `## 核心议题提炼`：按议题归纳关键观点、依据与分歧，关键处附轻量 `[MM:SS]`。
                - `## 行动项`：使用 `- [ ] 事项（负责人 / 时间）` 列出明确待办（无则省略）。
                - `## 风险与待确认`：列出阻塞项、潜在风险及待拍板问题（无则省略）。
            """.trimIndent(),
            quickTags = listOf("待办", "决策", "风险", "白板"),
        ),
        ScenePreset(
            id = "interview",
            name = "深度访谈 / 通用",
            description = "优先双声道；关注人物、名片、参考材料与问答观点。",
            recommendedChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
            visionSystemPrompt = "Read names, business cards, reference materials, and other visible context relevant to the interview.",
            summarySystemPrompt = """
                你是克制精炼的访谈与通用纪要助手，请以适合手机竖屏阅读的简洁中文提炼归纳（绝不照抄原话，严禁输出宽表格，无内容的章节直接省略）：
                - `## 核心摘要`：2~3 句概括核心主旨与结论。
                - `## 主题观点归纳`：按主题凝练分析与核心洞见，只给提炼后的结论并按需附轻量 `[MM:SS]`，严禁附带原文摘录或单独设原声汇总区。
                - `## 关键事实与后续`：仅记录关键人物、数据事实或待跟进事项（无则省略）。
            """.trimIndent(),
            quickTags = listOf("人物", "观点", "资料", "金句"),
        ),
    )
}
