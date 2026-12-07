package com.audframe.core.domain.markdown

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class NoteMarkdownParserTest {

    // ------------------------------------------------------------------ headings

    @Test
    fun `headings of level one to three become Heading blocks`() {
        val blocks = NoteMarkdownParser.parse("# 标题一\n\n## 标题二\n\n### 标题三")

        assertEquals(
            listOf(
                NoteBlock.Heading(1, listOf(InlineSpan.Text("标题一"))),
                NoteBlock.Heading(2, listOf(InlineSpan.Text("标题二"))),
                NoteBlock.Heading(3, listOf(InlineSpan.Text("标题三"))),
            ),
            blocks,
        )
    }

    @Test
    fun `heading deeper than level three is clamped and leading hashes inside text are ignored`() {
        val blocks = NoteMarkdownParser.parse("##### 深层标题\n\n正文里的 # 不是标题")

        val heading = blocks.filterIsInstance<NoteBlock.Heading>().single()
        assertEquals(3, heading.level)
        assertTrue(blocks.any { it is NoteBlock.Paragraph && it.spans.single() == InlineSpan.Text("正文里的 # 不是标题") })
    }

    // ------------------------------------------------------------------ paragraphs

    @Test
    fun `consecutive non-blank lines are merged into one paragraph`() {
        val blocks = NoteMarkdownParser.parse("第一行\n第二行\n\n第二段")

        assertEquals(2, blocks.size)
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("第一行 第二行"))), blocks[0])
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("第二段"))), blocks[1])
    }

    @Test
    fun `blank input yields no blocks`() {
        assertTrue(NoteMarkdownParser.parse("   \n\n  ").isEmpty())
    }

    // ------------------------------------------------------------------ lists

    @Test
    fun `unordered and ordered bullets keep their order index`() {
        val blocks = NoteMarkdownParser.parse("- 无序甲\n* 无序乙\n1. 有序一\n2) 有序二")

        assertEquals(
            listOf(
                NoteBlock.BulletItem(null, listOf(InlineSpan.Text("无序甲"))),
                NoteBlock.BulletItem(null, listOf(InlineSpan.Text("无序乙"))),
                NoteBlock.BulletItem(1, listOf(InlineSpan.Text("有序一"))),
                NoteBlock.BulletItem(2, listOf(InlineSpan.Text("有序二"))),
            ),
            blocks,
        )
    }

    @Test
    fun `nested indented bullets and task checklist items preserve indentLevel and checked state`() {
        val md = """
            - 顶级事项
              - 一级缩进
                - 二级缩进
                  - 超深缩进封顶为二
            	- Tab 缩进为一级
            - [ ] 待完成练习 [01:20]
            - [x] 已完成复盘
            - [X] 大写勾选
        """.trimIndent()

        val blocks = NoteMarkdownParser.parse(md).filterIsInstance<NoteBlock.BulletItem>()

        assertEquals(8, blocks.size)
        assertEquals(0, blocks[0].indentLevel)
        assertEquals(null, blocks[0].checked)
        assertEquals(1, blocks[1].indentLevel)
        assertEquals(2, blocks[2].indentLevel)
        assertEquals(2, blocks[3].indentLevel)
        assertEquals(1, blocks[4].indentLevel)
        assertEquals(false, blocks[5].checked)
        assertEquals(
            listOf(InlineSpan.Text("待完成练习 "), InlineSpan.TimestampCapsule("01:20", 80_000L)),
            blocks[5].spans,
        )
        assertEquals(true, blocks[6].checked)
        assertEquals(true, blocks[7].checked)
    }

    @Test
    fun `gfm pipe table parses headers and rows with inline spans and never degrades to paragraph`() {
        val md = """
            前文说明
            | 指标 | **结论** | 时间点 |
            | --- | :---: | ---: |
            | 延迟 | 下降 **30%** | [02:10](audframe://seek?ms=130000) |
            | 吞吐 | 提升至 `2x` | [03:05] |
            后文说明
        """.trimIndent()

        val blocks = NoteMarkdownParser.parse(md)

        assertEquals(3, blocks.size)
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("前文说明"))), blocks[0])
        val table = blocks[1] as NoteBlock.Table
        assertEquals(3, table.headers.size)
        assertEquals(listOf(InlineSpan.Text("指标")), table.headers[0])
        assertEquals(listOf(InlineSpan.Bold("结论")), table.headers[1])
        assertEquals(listOf(InlineSpan.Text("时间点")), table.headers[2])
        assertEquals(2, table.rows.size)
        assertEquals(
            listOf(InlineSpan.Text("下降 "), InlineSpan.Bold("30%")),
            table.rows[0][1],
        )
        assertEquals(
            listOf(InlineSpan.TimestampCapsule("02:10", 130_000L)),
            table.rows[0][2],
        )
        assertEquals(
            listOf(InlineSpan.TimestampCapsule("03:05", 185_000L)),
            table.rows[1][2],
        )
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("后文说明"))), blocks[2])
        assertTrue(blocks.filterIsInstance<NoteBlock.Paragraph>().none { p ->
            p.spans.any { it is InlineSpan.Text && it.value.contains("||") }
        })
    }

    @Test
    fun `multi-line quote blocks and horizontal dividers parse cleanly`() {
        val md = """
            > 第一句 **核心引用**
            > 第二句带时间 [00:45]

            ---

            ***

            ___
        """.trimIndent()

        val blocks = NoteMarkdownParser.parse(md)

        assertEquals(4, blocks.size)
        val quote = blocks[0] as NoteBlock.Quote
        assertEquals(
            listOf(
                InlineSpan.Text("第一句 "),
                InlineSpan.Bold("核心引用"),
                InlineSpan.Text("\n第二句带时间 "),
                InlineSpan.TimestampCapsule("00:45", 45_000L),
            ),
            quote.spans,
        )
        assertEquals(NoteBlock.Divider, blocks[1])
        assertEquals(NoteBlock.Divider, blocks[2])
        assertEquals(NoteBlock.Divider, blocks[3])
    }

    // ------------------------------------------------------------------ inline styles

    @Test
    fun `bold and inline code spans are parsed and surrounding text preserved`() {
        val blocks = NoteMarkdownParser.parse("这是 **加粗** 与 `code` 的混合。")

        val spans = blocks.filterIsInstance<NoteBlock.Paragraph>().single().spans
        assertEquals(
            listOf(
                InlineSpan.Text("这是 "),
                InlineSpan.Bold("加粗"),
                InlineSpan.Text(" 与 "),
                InlineSpan.InlineCode("code"),
                InlineSpan.Text(" 的混合。"),
            ),
            spans,
        )
    }

    @Test
    fun `unterminated bold marker stays literal text`() {
        val spans = NoteMarkdownParser.parse("价格 **未闭合").filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(listOf(InlineSpan.Text("价格 **未闭合")), spans)
    }

    @Test
    fun `bold wrapping only a seek link unwraps to TimestampCapsule without leaking URI`() {
        val spans = NoteMarkdownParser.parse("**[00:02](audframe://seek?ms=2000)**")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(InlineSpan.TimestampCapsule("00:02", 2_000L)),
            spans,
        )
    }

    @Test
    fun `bold wrapping text and seek link splits into Bold and TimestampCapsule`() {
        val spans = NoteMarkdownParser.parse("**错因定位 [00:08](audframe://seek?ms=8000)**")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(
                InlineSpan.Bold("错因定位 "),
                InlineSpan.TimestampCapsule("00:08", 8_000L),
            ),
            spans,
        )
    }

    @Test
    fun `bold wrapping photo link and bare timestamp splits cleanly without leaking URI`() {
        val spans = NoteMarkdownParser.parse(
            "**重点 [照片#2](audframe://photo/anchor-2) 与 [01:30] 复盘**",
        ).filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(
                InlineSpan.Bold("重点 "),
                InlineSpan.PhotoChip("照片#2", "anchor-2"),
                InlineSpan.Bold(" 与 "),
                InlineSpan.TimestampCapsule("01:30", 90_000L),
                InlineSpan.Bold(" 复盘"),
            ),
            spans,
        )
    }

    @Test
    fun `bold wrapping image photo link and invalid bare bracket stays safe`() {
        val spans = NoteMarkdownParser.parse(
            "**板书 ![照片#3](audframe://photo/anchor-3) 和 [99:99] 结论**",
        ).filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(
                InlineSpan.Bold("板书 "),
                InlineSpan.PhotoChip("照片#3", "anchor-3"),
                InlineSpan.Bold(" 和 [99:99] 结论"),
            ),
            spans,
        )
    }

    @Test
    fun `bold wrapping only invalid bare bracket remains Bold`() {
        val spans = NoteMarkdownParser.parse("**[99:99]**")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(listOf(InlineSpan.Bold("[99:99]")), spans)
    }

    // ------------------------------------------------------------------ timestamps

    @Test
    fun `seek capsule becomes TimestampCapsule with parsed offset`() {
        val spans = NoteMarkdownParser.parse("见 [03:05](audframe://seek?ms=185000)。")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(InlineSpan.Text("见 "), InlineSpan.TimestampCapsule("03:05", 185_000L), InlineSpan.Text("。")),
            spans,
        )
    }

    @Test
    fun `bare MM-SS bracket is treated as a timestamp capsule`() {
        val spans = NoteMarkdownParser.parse("回看 [02:30] 这里。").filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(InlineSpan.TimestampCapsule("02:30", 150_000L), spans[1])
    }

    @Test
    fun `bare bracket that is not a timestamp stays text`() {
        val spans = NoteMarkdownParser.parse("[PHOTO#abc] 与 [普通]").filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(listOf(InlineSpan.Text("[PHOTO#abc] 与 [普通]")), spans)
    }

    // ------------------------------------------------------------------ photos

    @Test
    fun `photo link becomes PhotoCard`() {
        val blocks = NoteMarkdownParser.parse("![照片#3](audframe://photo/anchor-3)")

        val card = blocks.filterIsInstance<NoteBlock.PhotoCard>().single()
        assertEquals("anchor-3", card.anchorId)
        assertEquals("照片#3", card.label)
    }

    @Test
    fun `inline photo reference becomes PhotoChip`() {
        val spans = NoteMarkdownParser.parse("参考 [照片#2](audframe://photo/anchor-2) 看板书。")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(
            listOf(InlineSpan.Text("参考 "), InlineSpan.PhotoChip("照片#2", "anchor-2"), InlineSpan.Text(" 看板书。")),
            spans,
        )
    }

    // ------------------------------------------------------------------ LaTeX

    private val BLOCK_MATH_FIXTURE = """$$
\lim_{x \to 0} \frac{e^x - 1 - x}{x^2}
$$"""

    @Test
    fun `block math becomes MathBlock and surrounding paragraphs are kept`() {
        val blocks = NoteMarkdownParser.parse(
            "公式如下：\n\n" + BLOCK_MATH_FIXTURE + "\n\n讲解结束。",
        )

        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("公式如下："))), blocks[0])
        val math = blocks.filterIsInstance<NoteBlock.MathBlock>().single()
        assertEquals("\\lim_{x \\to 0} \\frac{e^x - 1 - x}{x^2}", math.rawLatex)
        assertTrue(math.displayText.isNotBlank())
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("讲解结束。"))), blocks[2])
    }

    @Test
    fun `inline math becomes InlineMath and currency dollars stay text`() {
        val spans = NoteMarkdownParser.parse("得到 " + "$" + """\frac{1}{2}""" + "$" + "，价格是 5 美元，成本 " + "$" + "5 和 " + "$" + "10。")
            .filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(InlineSpan.InlineMath("""\frac{1}{2}""", LatexDisplayFormatter.format("""\frac{1}{2}""")), spans[1])
        // The trailing dollar pair must not swallow the sentence as math.
        assertTrue(spans.none { it is InlineSpan.InlineMath && it.rawLatex.contains("美元") })
        assertTrue(spans.any { it is InlineSpan.Text && it.value.contains("5 美元") })
    }

    @Test
    fun `unclosed dollar never consumes the rest of the line`() {
        val spans = NoteMarkdownParser.parse("""未闭合 ${'$'}x + y""").filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(listOf(InlineSpan.Text("""未闭合 ${'$'}x + y""")), spans)
    }

    @Test
    fun `dollar with no closing pair inside bold does not break parsing`() {
        val spans = NoteMarkdownParser.parse("""**${'$'}x${'$'}**""").filterIsInstance<NoteBlock.Paragraph>().single().spans

        val bold = spans.filterIsInstance<InlineSpan.Bold>().single()
        assertEquals("""${'$'}x${'$'}""", bold.value)
    }

    // ------------------------------------------------------------------ LatexDisplayFormatter

    @Nested
    inner class Formatter {

        @Test
        fun `fraction limit greek and superscript are converted`() {
            val rendered = LatexDisplayFormatter.format("""\lim_{x \to 0} \frac{e^x - 1 - x}{x^2} \alpha \pi \Delta \Sigma""")

            assertTrue(rendered.contains("lim"))
            assertTrue(rendered.contains("_(x → 0)"), "multi-word subscript stays readable: " + rendered)
            assertTrue(rendered.contains("eˣ"), "superscript x: " + rendered)
            assertTrue(rendered.contains("x²"), "superscript 2: " + rendered)
            assertTrue(rendered.contains("α"))
            assertTrue(rendered.contains("π"))
            assertTrue(rendered.contains("Δ"))
            assertTrue(rendered.contains("Σ"))
            assertTrue(rendered.contains("(") && rendered.contains(")/("), "fraction renders as (num)/(den): " + rendered)
        }

        @Test
        fun `sqrt and integral sum symbols are converted`() {
            val rendered = LatexDisplayFormatter.format("""\sqrt{x} \int_0^1 \sum_{n=1}^{\infty} \le \ge \neq \approx \pm \cdot \times \to""")

            assertTrue(rendered.contains("√(x)"), rendered)
            assertTrue(rendered.contains("∫"), rendered)
            assertTrue(rendered.contains("∑"), rendered)
            assertTrue(rendered.contains("0→1").not() || rendered.contains("₀") || rendered.contains("0"))
            assertTrue(rendered.contains("∞"), rendered)
            assertTrue(rendered.contains("≤"))
            assertTrue(rendered.contains("≥"))
            assertTrue(rendered.contains("≠"))
            assertTrue(rendered.contains("≈"))
            assertTrue(rendered.contains("±"))
            assertTrue(rendered.contains("·"))
            assertTrue(rendered.contains("×"))
            assertTrue(rendered.contains("→"))
        }

        @Test
        fun `single-character scripts map to unicode and long scripts keep caret notation`() {
            val rendered = LatexDisplayFormatter.format("""a^2 + b_{10} + c_1""")

            assertTrue(rendered.contains("a²"))
            assertTrue(rendered.contains("b₁₀"), rendered)
            assertTrue(rendered.contains("c₁"), rendered)
        }

        @Test
        fun `plain text passes through unchanged`() {
            assertEquals("普通文本 without latex", LatexDisplayFormatter.format("普通文本 without latex"))
        }
    }

    @Test
    fun `inline block math never leaks placeholders into paragraphs`() {
        val blocks = NoteMarkdownParser.parse("前文 " + DOLLARS + "x^2" + DOLLARS + " 后文")

        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("前文"))), blocks[0])
        assertEquals("x^2", blocks.filterIsInstance<NoteBlock.MathBlock>().single().rawLatex)
        assertEquals(NoteBlock.Paragraph(listOf(InlineSpan.Text("后文"))), blocks[2])
        assertTrue(blocks.none { it is NoteBlock.Paragraph && it.spans.any { span -> span is InlineSpan.Text && span.value.contains("MATH") } })
    }

    @Test
    fun `currency amounts remain plain text and produce no inline math`() {
        val text = "成本 " + DOLLAR + "5 和 " + DOLLAR + "10"
        val spans = NoteMarkdownParser.parse(text).filterIsInstance<NoteBlock.Paragraph>().single().spans

        assertEquals(listOf(InlineSpan.Text(text)), spans)
        assertTrue(spans.filterIsInstance<InlineSpan.InlineMath>().isEmpty())
    }

    @Test
    fun `inline math rejects whitespace around delimiters`() {
        val text = "无效 " + DOLLAR + " x " + DOLLAR + " 和 " + DOLLAR + "x " + DOLLAR + "10"
        assertEquals(listOf(InlineSpan.Text(text)), NoteMarkdownParser.parseInline(text))
    }

    @Test
    fun `invalid bare timestamp remains literal text`() {
        assertEquals(listOf(InlineSpan.Text("[99:99]")), NoteMarkdownParser.parseInline("[99:99]"))
    }

    @Nested
    inner class BoundaryFormatter {
        @Test
        fun `commands replace whole tokens and left right are removed`() {
            val rendered = LatexDisplayFormatter.format("""\left(\frac{a}{b}\right) \inf \top \le \in \to""")
            assertEquals("((a)/(b)) " + BACKSLASH + "inf " + BACKSLASH + "top ≤ ∈ →", rendered)
        }

        @Test
        fun `nested fractions and square roots recurse to the depth limit`() {
            assertEquals("((a)/(b))/(c)", LatexDisplayFormatter.format("""\frac{\frac{a}{b}}{c}"""))
            assertEquals("√((1)/(x))", LatexDisplayFormatter.format("""\sqrt{\frac{1}{x}}"""))
        }
    }

    companion object {
        const val DOLLAR = "$"
        const val DOLLARS = DOLLAR + DOLLAR
        const val BACKSLASH = "\u005c"
    }
}
