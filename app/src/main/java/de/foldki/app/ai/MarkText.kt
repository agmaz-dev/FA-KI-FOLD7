package de.foldki.app.ai

/**
 * Bold spans **like this** for the display only (ab 4.11.1). Returns the full ranges including the two markers on
 * each side; the text itself, the copy and TTS stay unchanged. Strict rules so literal syntax survives:
 * no bold inside code, the opening ** must not follow a letter/digit/star and must be followed by a non-space,
 * the closing ** must follow a non-space and not be followed by a letter/digit/star. So A**B, A***B, x ** 2,
 * 2**3, *** and **kwargs stay literal. A span never crosses a line break.
 */
object MarkText {
    private val bold = Regex("(?<![\\p{L}\\p{N}*\\\\])\\*\\*(?=[^\\s*])([^\\n]*?[^\\s*\\\\])\\*\\*(?![\\p{L}\\p{N}*])")

    fun bold(text: String): List<IntRange> {
        if (!text.contains("**")) return emptyList()
        return bold.findAll(CodeText.mask(text)).map { it.range }.toList()
    }
}
