package de.foldki.app.ai

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.URL

class PageReaderTest {
    private fun ip(vararg b: Int) = InetAddress.getByAddress(b.map { it.toByte() }.toByteArray())
    private val publicIp: (String) -> Array<InetAddress> = { arrayOf(ip(93, 184, 216, 34)) }

    @Test fun blocksLocalAndLiteralHosts() {
        for (h in listOf("localhost", "router.local", "fritz.box.internal", "127.0.0.1", "10.0.0.1", "0x7f.1", "[::1]", "::1", "intranet", ""))
            assertTrue(h, PageReader.blockedHost(h))
        assertFalse(PageReader.blockedHost("www.samsung.com"))
        assertFalse(PageReader.blockedHost("de.wikipedia.org"))
    }

    @Test fun onlyPublicAddresses() {
        for (a in listOf(ip(127, 0, 0, 1), ip(10, 1, 2, 3), ip(192, 168, 0, 1), ip(172, 16, 0, 1), ip(169, 254, 1, 1), ip(100, 64, 0, 1), ip(0, 0, 0, 0)))
            assertFalse(a.hostAddress, PageReader.publicAddress(a))
        assertFalse(PageReader.publicAddress(InetAddress.getByName("::1")))
        assertFalse(PageReader.publicAddress(InetAddress.getByName("fd00::1")))
        assertTrue(PageReader.publicAddress(ip(93, 184, 216, 34)))
    }

    @Test fun urlRules() {
        assertTrue(PageReader.allowed(URL("https://example.com/a"), publicIp))
        assertFalse(PageReader.allowed(URL("http://example.com/a"), publicIp))
        assertFalse(PageReader.allowed(URL("https://user:pw@example.com/"), publicIp))
        assertFalse(PageReader.allowed(URL("https://example.com:8443/"), publicIp))
        assertFalse(PageReader.allowed(URL("https://example.com/")) { arrayOf(ip(192, 168, 1, 10)) }) // DNS points inside
        assertFalse(PageReader.allowed(URL("https://example.com/")) { arrayOf(ip(93, 184, 216, 34), ip(127, 0, 0, 1)) })
        assertFalse(PageReader.allowed(URL("https://example.com/")) { throw java.net.UnknownHostException() })
    }

    @Test fun extractsMainTextWithoutNoise() {
        val filler = "Lorem ipsum dolor sit amet. ".repeat(20)
        val html = """<html><head><script>var x = "geheim";</script><style>.a{}</style>
            <meta name="description" content="Galaxy Z Fold7 – Technische Daten und Preise im Überblick.">
            </head><body><nav>Menü Startseite Kontakt</nav><main><h1>Galaxy Z Fold7</h1><p>$filler</p>
            <p>Der Preis beträgt 2.099&nbsp;&euro; f&uuml;r 256&#160;GB.</p></main><footer>Impressum</footer></body></html>"""
        val out = PageReader.extract(html, "Fold7 Preis")!!
        assertTrue(out, out.contains("2.099 € für 256 GB"))
        assertFalse(out.contains("geheim")); assertFalse(out.contains("Menü")); assertFalse(out.contains("Impressum"))
        assertTrue(out.length <= PageReader.EXCERPT)
    }

    @Test fun tooLittleTextIsNull() {
        assertNull(PageReader.extract("<html><body>Hallo</body></html>", "x"))
    }

    @Test fun decodesEntities() {
        assertEquals("A & B <c> „d“ € ü", PageReader.decode("A &amp; B &lt;c&gt; &bdquo;d&ldquo; &#8364; &#xfc;"))
        assertEquals("&#99999999;", PageReader.decode("&#99999999;"))
    }
}
