package de.foldki.app.ai

/**
 * What the chat shows for an answer (ab 4.11.1) – like Claude: Markdown links [Name](https://…) appear as a short
 * clickable name, bare https addresses stay clickable, **bold** is bold. Only the display changes; the stored text,
 * the copy and code (blocks, inline code, unfinished blocks while streaming) stay exactly as written.
 */
object RichText {
    data class Piece(val text: String, val url: String? = null, val bold: Boolean = false)

    private val md = Regex("\\[([^\\[\\]\\n]{1,300})]\\((https?://[^\\s()]+(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)")

    fun pieces(text: String): List<Piece> {
        if (text.isEmpty()) return emptyList()
        val masked = CodeText.mask(text)
        val mdLinks = if (text.contains("](http")) md.findAll(masked).toList() else emptyList()
        val bolds = MarkText.bold(text)
        val bare = LinkText.find(text).filter { r -> mdLinks.none { m -> r.first <= m.range.last && r.last >= m.range.first } }
        val n = text.length
        val hidden = BooleanArray(n)
        for (b in bolds) { hidden[b.first] = true; hidden[b.first + 1] = true; hidden[b.last] = true; hidden[b.last - 1] = true }
        fun isBold(i: Int) = bolds.any { i >= it.first + 2 && i <= it.last - 2 }
        val mdAt = mdLinks.associateBy { it.range.first }
        val bareAt = bare.associateBy { it.first }

        val out = ArrayList<Piece>()
        val sb = StringBuilder()
        var curBold = false
        fun flush() { if (sb.isNotEmpty()) { out += Piece(sb.toString(), null, curBold); sb.setLength(0) } }
        var i = 0
        while (i < n) {
            val m = mdAt[i]
            if (m != null) {
                flush()
                out += Piece(text.substring(m.groups[1]!!.range), text.substring(m.groups[2]!!.range), isBold(i))
                i = m.range.last + 1; continue
            }
            val r = bareAt[i]
            if (r != null) {
                flush()
                out += Piece(text.substring(r), text.substring(r), isBold(i))
                i = r.last + 1; continue
            }
            if (hidden[i]) { i++; continue }
            val b = isBold(i)
            if (b != curBold) { flush(); curBold = b }
            sb.append(text[i]); i++
        }
        flush()
        return out
    }

    /** Displayed text (for tests): what the user sees, without link targets and bold markers. */
    fun visible(text: String): String = pieces(text).joinToString("") { it.text }

    /** For reading aloud: no "Quellen:" list, link names instead of addresses, no bare addresses. */
    fun spoken(text: String): String =
        text.replace(Regex("\\n*Quellen:\\n(•[^\\n]*\\n?)+"), "\n")
            .replace(md) { it.groupValues[1] }
            .replace(Regex("https?://\\S+"), "")
            .trim()

    /** A source line as Markdown link: brackets in the title and parentheses in the address are made safe. */
    fun sourceLine(title: String, url: String): String {
        val t = title.replace('[', '(').replace(']', ')').replace('\n', ' ').trim().ifBlank { url.substringAfter("://").substringBefore('/') }
        val u = url.replace(" ", "%20").replace("(", "%28").replace(")", "%29")
        return "• [$t]($u)"
    }
}
