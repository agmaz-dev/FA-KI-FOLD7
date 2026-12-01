package de.foldki.app.files

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxTest {
    @Test fun readsParagraphsAndEntities() {
        val xml = "<w:document><w:body><w:p><w:r><w:t>Rechnung Nr. 12</w:t></w:r></w:p><w:p><w:r><w:t>Betrag: 99 &amp; mehr</w:t><w:tab/><w:t>EUR</w:t></w:r></w:p></w:body></w:document>"
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("word/document.xml")); z.write(xml.toByteArray()); z.closeEntry() }
        assertEquals("Rechnung Nr. 12\nBetrag: 99 & mehr\tEUR", Docx.text(out.toByteArray().inputStream()))
    }
}
