package com.audframe.core.domain.markdown

import java.text.Normalizer

/**
 * Pure-Kotlin LaTeX → readable Unicode renderer for note formulas (SPEC 6.2: native rendering,
 * no WebView / KaTeX CDN). The output is intentionally plain: a single Unicode string that Compose
 * can render in a monospace math block. The raw LaTeX is kept by the caller for one-tap copy.
 */
object LatexDisplayFormatter {

    private val SYMBOL_COMMANDS: Map<String, String> = listOf(
        "\\lim" to "lim",
        "\\to" to "→",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\infty" to "∞",
        "\\leq" to "≤",
        "\\le" to "≤",
        "\\geq" to "≥",
        "\\ge" to "≥",
        "\\neq" to "≠",
        "\\ne" to "≠",
        "\\approx" to "≈",
        "\\pm" to "±",
        "\\cdot" to "·",
        "\\times" to "×",
        "\\div" to "÷",
        "\\int" to "∫",
        "\\sum" to "∑",
        "\\prod" to "∏",
        "\\partial" to "∂",
        "\\nabla" to "∇",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\in" to "∈",
        "\\notin" to "∉",
        "\\subset" to "⊂",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\emptyset" to "∅",
        "\\Rightarrow" to "⇒",
        "\\Leftarrow" to "⇐",
        "\\Leftrightarrow" to "⇔",
        "\\quad" to " ",
        "\\qquad" to "  ",
        "\\," to " ",
        "\\;" to " ",
        "\\!" to "",
        "\\log" to "log",
        "\\ln" to "ln",
        "\\sin" to "sin",
        "\\cos" to "cos",
        "\\tan" to "tan",
        "\\exp" to "exp",
        "\\max" to "max",
        "\\min" to "min",
    ).associate { (command, symbol) -> command.drop(1) to symbol }

    private val SHORT_COMMANDS = mapOf(',' to " ", ';' to " ", '!' to "")
    private const val MAX_RENDER_DEPTH = 6

    private val GREEK_COMMANDS: Map<String, String> = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "omicron" to "ο",
        "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ",
        "phi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Alpha" to "Α", "Beta" to "Β", "Gamma" to "Γ", "Delta" to "Δ", "Epsilon" to "Ε",
        "Zeta" to "Ζ", "Eta" to "Η", "Theta" to "Θ", "Iota" to "Ι", "Kappa" to "Κ",
        "Lambda" to "Λ", "Mu" to "Μ", "Nu" to "Ν", "Xi" to "Ξ", "Omicron" to "Ο",
        "Pi" to "Π", "Rho" to "Ρ", "Sigma" to "Σ", "Tau" to "Τ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Chi" to "Χ", "Psi" to "Ψ", "Omega" to "Ω",
        "varphi" to "φ", "varpi" to "ϖ", "vartheta" to "ϑ", "varepsilon" to "ε",
    )

    private val SUPERSCRIPT_MAP: Map<Char, Char> = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵',
        '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹', '+' to '⁺', '-' to '⁻',
        '=' to '⁼', '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ',
        'y' to 'ʸ', 'z' to 'ᶻ', 'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ',
        'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ',
        'l' to 'ˡ', 'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ',
        't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ',
    )

    private val SUBSCRIPT_MAP: Map<Char, Char> = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅',
        '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉', '+' to '₊', '-' to '₋',
        '=' to '₌', '(' to '₍', ')' to '₎', 'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ',
        'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ',
        'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ',
        'v' to 'ᵥ', 'x' to 'ₓ',
    )

    /** Render length budget so a runaway macro never produces an unbounded cell in the note list. */
    private const val MAX_OUTPUT_CHARS = 4_096

    fun format(rawLatex: String): String {
        val text = Normalizer.normalize(rawLatex.trim(), Normalizer.Form.NFC)
        if (text.isEmpty()) return ""
        // Delimiter commands are removed before token substitution. All named commands are then
        // replaced by whole token, so `\le` cannot corrupt `\left`, `\in` cannot corrupt `\inf`, etc.
        return render(text.replace("\\left", "").replace("\\right", ""), depth = 0).take(MAX_OUTPUT_CHARS)
    }

    private fun render(source: String, depth: Int): String {
        if (source.isEmpty()) return source
        if (depth >= MAX_RENDER_DEPTH) return source
        // Repeated structural passes let adjacent macros reveal their arguments without unbounded recursion.
        var text = replaceSqrt(source, depth)
        text = replaceFraction(text, depth)
        // Named commands run BEFORE scripts: a Unicode subscript such as `ₙ` is itself a letter, so
        // resolving `\sum_{n=1}` first would glue `\sum` + `ₙ` into one unknown token.
        text = replaceNamedCommands(text)
        text = replaceScripts(text)
        text = text.replace("{", "").replace("}", "")
        text = text.replace("~", " ").replace("\\\\", "\n")
        return text.replace(Regex("[ \\t]{2,}"), " ")
    }

    /** Named LaTeX commands plus the punctuation-only spacing commands. */
    private fun replaceNamedCommands(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            if (text[index] != '\\') {
                out.append(text[index])
                index++
                continue
            }
            if (index + 1 >= text.length) {
                out.append('\\')
                break
            }
            val punctuation = text[index + 1]
            if (punctuation == ',' || punctuation == ';' || punctuation == '!') {
                out.append(SHORT_COMMANDS.getValue(punctuation))
                index += 2
                continue
            }
            var end = index + 1
            while (end < text.length && text[end].let { it in 'a'..'z' || it in 'A'..'Z' }) end++
            if (end == index + 1) {
                out.append(text[index])
                index++
                continue
            }
            val name = text.substring(index + 1, end)
            out.append(SYMBOL_COMMANDS[name] ?: GREEK_COMMANDS[name] ?: "\\$name")
            index = end
        }
        return out.toString()
    }

    // ------------------------------------------------------------------ fractions

    /** `\frac{a}{b}` → `(a)/(b)`. Arguments are parsed by brace depth so nested fractions work. */
    private fun replaceFraction(text: String, depth: Int): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val command = "\\frac"
            if (text.startsWith(command, index)) {
                val firstArg = parseBraceGroup(text, index + command.length)
                if (firstArg != null) {
                    val secondArg = parseBraceGroup(text, firstArg.endIndex)
                    if (secondArg != null) {
                        out.append('(').append(render(firstArg.value, depth + 1)).append(")/(").append(render(secondArg.value, depth + 1)).append(')')
                        index = secondArg.endIndex
                        continue
                    }
                }
            }
            out.append(text[index])
            index++
        }
        return out.toString()
    }

    /** `\sqrt{x}` → `√(x)`; an optional `[n]` root index is rendered as `√[n](x)`. */
    private fun replaceSqrt(text: String, depth: Int): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val command = "\\sqrt"
            if (text.startsWith(command, index)) {
                var cursor = index + command.length
                var rootIndex: String? = null
                if (text.getOrNull(cursor) == '[') {
                    val close = text.indexOf(']', cursor + 1)
                    if (close > cursor) {
                        rootIndex = text.substring(cursor + 1, close)
                        cursor = close + 1
                    }
                }
                val argument = parseBraceGroup(text, cursor)
                if (argument != null) {
                    val prefix = if (rootIndex != null) "√[$rootIndex]" else "√"
                    out.append(prefix).append('(').append(render(argument.value, depth + 1)).append(')')
                    index = argument.endIndex
                    continue
                }
            }
            out.append(text[index])
            index++
        }
        return out.toString()
    }

    private class BraceGroup(val value: String, val endIndex: Int)

    /** Returns the contents of a balanced `{...}` group starting exactly at [startIndex]. */
    private fun parseBraceGroup(text: String, startIndex: Int): BraceGroup? {
        if (text.getOrNull(startIndex) != '{') return null
        var depth = 0
        for (i in startIndex until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return BraceGroup(text.substring(startIndex + 1, i), i + 1)
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ scripts

    /**
     * `^{..}` / `^c` and `_{..}` / `_c`. A single renderable character becomes a Unicode
     * super/subscript; anything else stays in caret/underscore notation so it is still readable.
     */
    private fun replaceScripts(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (ch == '^' || ch == '_') {
                val (body, next) = readScriptArgument(text, index + 1)
                if (body != null) {
                    out.append(renderScript(ch, body))
                    index = next
                    continue
                }
            }
            out.append(ch)
            index++
        }
        return out.toString()
    }

    private fun readScriptArgument(text: String, start: Int): Pair<String?, Int> {
        if (start >= text.length) return null to start
        if (text[start] == '{') {
            val group = parseBraceGroup(text, start) ?: return null to start
            return group.value to group.endIndex
        }
        // A backslash command counts as a single argument token, e.g. `\sum_{n=1}^{\infty}`.
        if (text[start] == '\\') {
            var end = start + 1
            while (end < text.length && text[end].let { it in 'a'..'z' || it in 'A'..'Z' }) end++
            if (end == start + 1) return null to start
            return text.substring(start, end) to end
        }
        // Single code point (surrogate pairs count as one).
        val codePoint = text.codePointAt(start)
        return String(Character.toChars(codePoint)) to (start + Character.charCount(codePoint))
    }

    private fun renderScript(marker: Char, body: String): String {
        val map = if (marker == '^') SUPERSCRIPT_MAP else SUBSCRIPT_MAP
        // Only compact, purely renderable bodies become Unicode scripts. Multi-word arguments such
        // as `x \to 0` fall back to caret/underscore notation, which stays readable at any length.
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty() || trimmedBody.any { it.isWhitespace() || it == '\\' }) {
            return buildFallback(marker, body)
        }
        val translated = buildString(trimmedBody.length) {
            for (ch in trimmedBody) {
                val replacement = map[ch] ?: return buildFallback(marker, body)
                append(replacement)
            }
        }
        return translated
    }

    private fun buildFallback(marker: Char, body: String): String = "$marker($body)"

    private fun collapseSpaces(text: String): String = text.replace(Regex("[ \\t]{2,}"), " ")
}
