package de.foldki.app.ai

import org.junit.Assert.*
import org.junit.Test

class LinkTextTest {
    private fun links(t: String) = LinkText.find(t).map { t.substring(it) }

    @Test fun plainAndPunctuation() {
        assertEquals(listOf("https://www.google.com"), links("Siehe https://www.google.com."))
        assertEquals(listOf("https://a.de/x?y=1&z=2"), links("Link: https://a.de/x?y=1&z=2, danach Text"))
        assertEquals(listOf("https://example.com/a"), links("(https://example.com/a)"))
        assertEquals(listOf("https://example.com"), links("[Quelle](https://example.com)"))
    }

    @Test fun keepsBalancedBrackets() {
        assertEquals(listOf("https://de.wikipedia.org/wiki/Fold_(Begriff)"), links("https://de.wikipedia.org/wiki/Fold_(Begriff)"))
    }

    @Test fun noLinksInCode() {
        val f = "```"
        assertTrue(links("${f}js\nfetch('https://api.example.com/x')\n$f").isEmpty())
        assertTrue(links("Nutze `https://x.example.com` hier").isEmpty())
        assertTrue(links("${f}python\nurl = 'https://stream.example.com'").isEmpty()) // unfinished fence while streaming
        assertEquals(listOf("https://ok.example.com"), links("${f}\ncode\n$f\nhttps://ok.example.com"))
    }

    @Test fun rangesNeverChangeText() {
        val t = "A**B https://x.example.com/a__b A__B"
        val r = LinkText.find(t).single()
        assertEquals("https://x.example.com/a__b", t.substring(r))
        assertEquals(t, t.substring(0, r.first) + t.substring(r) + t.substring(r.last + 1))
    }

    @Test fun ignoresBrokenUrls() {
        assertTrue(links("http:// nichts").isEmpty())
        assertTrue(links("https://x").isEmpty())
    }
}
