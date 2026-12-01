package de.foldki.app.ai

/** Plain chat text must not lose literal syntax. Document export has its own formatting. */
object TextIntegrity {
    const val PROBE = "FA_TEXT_DIAG"
    fun isProbe(text: String): Boolean = text.lineSequence().firstOrNull()?.trim() == PROBE
    fun preserve(text: String): Boolean = CodeText.hasCode(text) ||
        text.any { it == '*' || it == '_' || it == '\u0060' || it == '\\' || it == '~' }
    // A transcription request is not a calculation, even when it contains an equation.
    fun exactRequest(text: String): Boolean {
        val instruction = text.substringBefore("\n```").take(800)
        return Regex("(?i)unverändert|zeichengetreu|wortgetreu|exakt.*(zurück|wieder|ausgeben)|(?:ausschließlich|nur).*folgende.*(?:zeile|code|text)|(?:copy|repeat|return).*verbatim").containsMatchIn(instruction)
    }
    fun codeTask(text: String): Boolean = CodeText.hasCode(text) ||
        Regex("(?i)\\b(python|javascript|typescript|kotlin|unit.tests?|syntaxfehler|programmier(?:code|aufgabe|en)|potenzoperator|quellcode)\\b").containsMatchIn(text) ||
        Regex("\\*\\*|__[A-Za-z0-9_]+__").containsMatchIn(text)
    fun chat(text: String): String = if (preserve(text)) text else de.foldki.app.export.DocumentParser.display(text)
    fun copy(text: String): String = text
}
