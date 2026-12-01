package de.foldki.app.ai

import org.junit.Assert.*
import org.junit.Test

class MarkTextTest {
    private fun inner(t: String) = MarkText.bold(t).map { t.substring(it.first + 2, it.last - 1) }

    @Test fun boldHeadingsAndWords() {
        assertEquals(listOf("Was ich aber tun kann, ist:"), inner("**Was ich aber tun kann, ist:**"))
        assertEquals(listOf("detaillierte Zusammenfassung"), inner("eine **detaillierte Zusammenfassung** der Daten"))
        assertEquals(listOf("eins", "zwei"), inner("**eins** und **zwei**"))
    }

    @Test fun literalSyntaxStaysUntouched() {
        val f = "```"
        for (t in listOf("A*B", "A**B", "A***B", "A__B", "***", "x ** 2", "2**3 und 4**5", "return x ** 2", "f(**kwargs)",
            "A**B A**B", "** nicht fett **", "${f}python\nprint(**fett**)\n$f", "Nutze `**x**`", "\\**kein\\**"))
            assertTrue(t, MarkText.bold(t).isEmpty())
    }

    @Test fun neverAcrossLines() {
        assertTrue(MarkText.bold("**Anfang\nEnde**").isEmpty())
    }
}
