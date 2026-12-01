package de.foldki.app.files

import java.io.InputStream
import java.util.zip.ZipInputStream

/** Plain text of a Word file (.docx = ZIP with word/document.xml); "" if it is not a readable .docx. */
object Docx {
    fun text(input: InputStream): String {
        input.use { stream ->
            ZipInputStream(stream).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name == "word/document.xml") return fromXml(zip.readBytes().toString(Charsets.UTF_8))
                    e = zip.nextEntry
                }
            }
        }
        return ""
    }

    fun fromXml(xml: String): String =
        xml.replace("</w:p>", "\n").replace("<w:tab/>", "\t").replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
            .lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
}
