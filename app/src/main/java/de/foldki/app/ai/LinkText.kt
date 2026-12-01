package de.foldki.app.ai

/**
 * Finds clickable web links in an answer (ab 4.10.2). Only positions are returned – the text itself is never changed.
 * Links inside code (fences, indented blocks, inline `code`, also unfinished fences while streaming) are skipped,
 * so code samples stay literal. Trailing punctuation and unbalanced closing brackets are not part of the link.
 */
object LinkText {
    private val url = Regex("https?://[^\\s<>\\[\\]`\"]+")

    fun find(text: String): List<IntRange> {
        if (!text.contains("http")) return emptyList()
        val visible = CodeText.mask(text)
        return url.findAll(visible).mapNotNull { m -> trim(m.value)?.let { m.range.first until m.range.first + it.length } }.toList()
    }

    private fun trim(raw: String): String? {
        var u = raw
        while (u.isNotEmpty()) {
            val last = u.last()
            u = when {
                last in ".,;:!?'*_" -> u.dropLast(1)
                last == ')' && u.count { it == ')' } > u.count { it == '(' } -> u.dropLast(1)
                else -> break
            }
        }
        val host = u.substringAfter("://").substringBefore('/')
        return u.takeIf { host.contains('.') && host.length >= 4 }
    }
}
