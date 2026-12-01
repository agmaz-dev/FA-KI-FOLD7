package de.foldki.app.ai

import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL

/**
 * Website reader for web search results (ab 4.10.2).
 * Only public HTTPS pages: no IP literals, no local names, every host (also after a redirect) must resolve
 * to public addresses only. Redirects are followed manually (max. 3) and checked again on each hop.
 * Reads at most [MAX_CHARS] characters of HTML and returns a short plain-text excerpt around the search words.
 */
object PageReader {
    const val MAX_CHARS = 200_000
    const val EXCERPT = 1200
    private const val MAX_REDIRECTS = 3
    private const val TIMEOUT_MS = 5000

    /** Name-based check (no DNS): rejects IP literals, local names and anything that is not a normal domain. */
    fun blockedHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.isBlank() || !h.contains('.')) return true
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal") ||
            h.endsWith(".lan") || h.endsWith(".home") || h.endsWith(".arpa")) return true
        if (h.contains(':') || h.startsWith('[')) return true            // IPv6 literal
        if (h.matches(Regex("[0-9.]+")) || h.matches(Regex("0x[0-9a-f.x]+"))) return true // IPv4 literal (also hex)
        return !h.matches(Regex("[a-z0-9.-]+"))
    }

    /** True only for globally routable unicast addresses. */
    fun publicAddress(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
        val b = a.address
        if (a is Inet4Address) {
            val x = b[0].toInt() and 0xff; val y = b[1].toInt() and 0xff
            if (x == 0 || x >= 224) return false
            if (x == 100 && y in 64..127) return false   // carrier-grade NAT
            if (x == 192 && y == 0 && (b[2].toInt() and 0xff) == 0) return false
            if (x == 198 && (y == 18 || y == 19)) return false
        }
        if (a is Inet6Address) {
            val x = b[0].toInt() and 0xff
            if (x == 0xfc || x == 0xfd) return false     // unique local
            if (b.take(10).all { it.toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff)
                return publicAddress(InetAddress.getByAddress(b.copyOfRange(12, 16))) // IPv4-mapped
        }
        return true
    }

    /** URL allowed: https, no user info, normal port, public host. [resolve] is replaceable for tests. */
    fun allowed(url: URL, resolve: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }): Boolean {
        if (url.protocol != "https" || url.userInfo != null) return false
        if (url.port != -1 && url.port != 443) return false
        if (blockedHost(url.host)) return false
        val addrs = runCatching { resolve(url.host) }.getOrNull() ?: return false
        return addrs.isNotEmpty() && addrs.all { publicAddress(it) }
    }

    /** Fetches a page (blocking, call on Dispatchers.IO). Null if blocked, unreachable, not HTML or too little text. */
    fun read(rawUrl: String, query: String, userAgent: String): String? {
        var url = runCatching { URL(rawUrl) }.getOrNull() ?: return null
        repeat(MAX_REDIRECTS + 1) {
            if (!allowed(url)) return null
            val c = (url.openConnection() as? HttpURLConnection) ?: return null
            c.connectTimeout = TIMEOUT_MS; c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            c.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.5")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    url = runCatching { URL(url, loc) }.getOrNull() ?: return null
                    return@repeat
                }
                if (code != 200) return null
                val type = c.contentType.orEmpty().lowercase()
                if (!type.contains("text/html") && !type.contains("xhtml")) return null
                val cs = Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1)
                val charset = runCatching { charset(cs ?: "UTF-8") }.getOrDefault(Charsets.UTF_8)
                val html = c.inputStream.bufferedReader(charset).use { r ->
                    val buf = CharArray(8192); val out = StringBuilder()
                    while (out.length < MAX_CHARS) {
                        val n = r.read(buf, 0, minOf(buf.size, MAX_CHARS - out.length))
                        if (n <= 0) break
                        out.append(buf, 0, n)
                    }
                    out.toString()
                }
                return extract(html, query)
            } catch (e: Exception) {
                return null
            } finally { c.disconnect() }
        }
        return null // too many redirects
    }

    /** Plain text of the main content; prefers <main>/<article>, then a window around the first search word. */
    fun extract(html: String, query: String, max: Int = EXCERPT): String? {
        val meta = Regex("<meta[^>]+(?:name|property)=\"(?:og:)?description\"[^>]+content=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { decode(it).trim() }.orEmpty()
        val noise = Regex("<(script|style|noscript|nav|footer|header|aside|svg|form|template)\\b[^>]*>[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE)
        val cleaned = html.replace(Regex("<!--[\\s\\S]*?-->"), " ").replace(noise, " ")
        val main = Regex("<(main|article)\\b[^>]*>([\\s\\S]*?)</\\1\\s*>", RegexOption.IGNORE_CASE).findAll(cleaned)
            .map { it.groupValues[2] }.maxByOrNull { it.length }
        val text = toText(main?.takeIf { toText(it).length >= 200 } ?: cleaned)
        val body = window(text, query, max)
        val out = when {
            meta.length >= 40 && !body.contains(meta.take(40)) -> (meta + " … " + body).take(max)
            else -> body
        }.trim()
        return out.takeIf { it.length >= 100 }
    }

    private fun toText(html: String): String = decode(
        html.replace(Regex("<(br|p|div|li|tr|h[1-6])\\b[^>]*>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
    ).replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    /** Text window that starts shortly before the first search word (min. 4 letters) found in the page. */
    private fun window(text: String, query: String, max: Int): String {
        if (text.length <= max) return text
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 }
        val lower = text.lowercase()
        val hit = words.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: return text.take(max)
        var start = (hit - max / 4).coerceAtLeast(0)
        if (start > 0) text.indexOf(' ', start).takeIf { it in start until hit }?.let { start = it + 1 }
        return text.substring(start, minOf(text.length, start + max))
    }

    fun decode(s: String): String = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.takeIf { it in 1..0x10FFFF }?.let { cp -> String(Character.toChars(cp)) } ?: m.value
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.takeIf { it in 1..0x10FFFF }?.let { cp -> String(Character.toChars(cp)) } ?: m.value
            else -> ENTITIES[e] ?: m.value
        }
    }

    private val ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "euro" to "€", "auml" to "ä", "ouml" to "ö", "uuml" to "ü", "Auml" to "Ä", "Ouml" to "Ö", "Uuml" to "Ü",
        "szlig" to "ß", "ndash" to "–", "mdash" to "—", "hellip" to "…", "copy" to "©", "reg" to "®", "bdquo" to "„",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’", "times" to "×", "middot" to "·", "deg" to "°"
    )
}
