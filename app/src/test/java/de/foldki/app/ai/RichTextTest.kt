package de.foldki.app.ai

import org.junit.Assert.*
import org.junit.Test

class RichTextTest {
    @Test fun markdownLinkShowsOnlyName() {
        val t = "Bei [idealo](https://www.idealo.de/preisvergleich/x.html) ab 2.499 €."
        assertEquals("Bei idealo ab 2.499 €.", RichText.visible(t))
        val link = RichText.pieces(t).single { it.url != null }
        assertEquals("idealo", link.text)
        assertEquals("https://www.idealo.de/preisvergleich/x.html", link.url)
    }

    @Test fun sourcesListBecomesShortClickableNames() {
        val line = RichText.sourceLine("Apple MacBook Pro 16\" M4 [2024] ab 2.499,00 - idealo", "https://www.idealo.de/a_(b).html")
        assertEquals("• [Apple MacBook Pro 16\" M4 (2024) ab 2.499,00 - idealo](https://www.idealo.de/a_%28b%29.html)", line)
        val p = RichText.pieces("Quellen:\n$line").single { it.url != null }
        assertEquals("https://www.idealo.de/a_%28b%29.html", p.url)
        assertFalse(RichText.visible("Quellen:\n$line").contains("https"))
    }

    @Test fun wikipediaParenthesesInMarkdownLink() {
        val p = RichText.pieces("[Fold](https://de.wikipedia.org/wiki/Fold_(Begriff))").single()
        assertEquals("Fold", p.text); assertEquals("https://de.wikipedia.org/wiki/Fold_(Begriff)", p.url)
    }

    @Test fun bareLinkAndBoldStillWork() {
        val ps = RichText.pieces("**Tipp:** siehe https://example.com.")
        assertEquals("Tipp:", ps[0].text); assertTrue(ps[0].bold)
        assertEquals("https://example.com", ps.single { it.url != null }.url)
        assertEquals("Tipp: siehe https://example.com.", RichText.visible("**Tipp:** siehe https://example.com."))
    }

    @Test fun codeAndLiteralsUntouched() {
        val f = "```"
        for (t in listOf("A**B", "x ** 2", "${f}md\n[a](https://x.example.com)\n$f", "Nutze `[a](https://x.example.com)`", "arr[0](1)"))
            assertEquals(t, RichText.visible(t))
    }

    @Test fun spokenWithoutAddresses() {
        assertEquals("Bei idealo günstig.", RichText.spoken("Bei [idealo](https://idealo.de) günstig.\n\nQuellen:\n• [x](https://x.de)"))
    }
}
