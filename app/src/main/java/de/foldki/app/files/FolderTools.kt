package de.foldki.app.files

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import de.foldki.app.data.Attachments
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Ab 4.11.1: the AI may search and read files in folders the user shared (Settings → Werkzeuge → Ordner auf dem Handy).
 * Android's folder picker grants access to exactly these folders and their subfolders – nothing else on the phone.
 * Read only: listing, searching, reading text (text files, PDF, Word .docx, photos with OCR).
 * Paths for the model: "<Ordnername>/Unterordner/Datei.pdf".
 */
class FolderTools(private val context: Context, folders: List<String>, private val attachments: Attachments) {
    private data class Root(val name: String, val tree: Uri)
    private data class Entry(val name: String, val docId: String, val mime: String, val size: Long, val modified: Long) {
        val isDir get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private val roots: List<Root> = folders.mapNotNull { s ->
        runCatching { Uri.parse(s) }.getOrNull()?.let { u -> Root(folderName(s), u) }
    }

    companion object {
        const val PREFIX = "datei_"
        const val READ_CHARS = 4000
        private const val MAX_SCAN = 4000
        private const val MAX_DEPTH = 8

        /** Tool list for the model (name with parameters, description). */
        val SPECS = listOf(
            "datei_ordner" to "zeigt die freigegebenen Ordner",
            "datei_liste (pfad)" to "listet Dateien und Unterordner, z. B. {\"name\":\"datei_liste\",\"pfad\":\"Download\"}",
            "datei_suche (begriff, pfad?)" to "sucht Dateien nach Namen in allen freigegebenen Ordnern samt Unterordnern",
            "datei_lesen (pfad)" to "liest den Text einer Datei (Text, PDF, Word, Foto mit Texterkennung)",
        )

        /** Readable name of a shared folder: "primary:Download/Rechnungen" → "Rechnungen". */
        fun folderName(treeUri: String): String {
            val id = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(treeUri)) }.getOrNull()
                ?: Uri.decode(treeUri).substringAfterLast('/')
            val path = id.substringAfter(':')
            return path.trimEnd('/').substringAfterLast('/').ifBlank { if (id.startsWith("primary")) "Interner Speicher" else id.substringBefore(':') }
        }

        private val TEXT_EXT = setOf(
            "txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "log", "ini", "conf", "yaml", "yml", "kt", "kts", "java",
            "js", "ts", "py", "c", "cpp", "h", "sh", "bat", "css", "sql", "properties", "gradle", "srt", "vcf", "ics",
        )
    }

    /** Runs one tool call; returns the result text for the model. [onText] shows a short progress line in the chat. */
    suspend fun run(name: String, call: JSONObject, onText: suspend (String) -> Unit): String {
        if (roots.isEmpty()) return "Fehler: Es sind keine Ordner freigegeben (Einstellungen → Werkzeuge → Ordner auf dem Handy)."
        return when (name) {
            "datei_ordner" -> { onText("🗂 Ordner ansehen\n"); folders() }
            "datei_liste" -> { val p = call.optString("pfad").ifBlank { call.optString("path") }; onText("🗂 Ordner: ${p.ifBlank { "alle" }}\n"); list(p) }
            "datei_suche" -> {
                val q = call.optString("begriff").ifBlank { call.optString("query") }
                onText("🗂 Suche: $q\n"); search(q, call.optString("pfad").ifBlank { call.optString("path") })
            }
            "datei_lesen" -> { val p = call.optString("pfad").ifBlank { call.optString("path") }; onText("🗂 Lese: $p\n"); read(p) }
            else -> "Fehler: Werkzeug \"$name\" gibt es nicht."
        }
    }

    private fun folders(): String = buildString {
        append("Freigegebene Ordner:\n")
        roots.forEach { r -> append("- ").append(r.name).append('\n') }
    }

    private fun children(tree: Uri, docId: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val out = ArrayList<Entry>()
        context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Entry(
                    name = c.getString(1) ?: continue, docId = c.getString(0) ?: continue, mime = c.getString(2) ?: "",
                    size = if (c.isNull(3)) -1 else c.getLong(3), modified = if (c.isNull(4)) 0 else c.getLong(4),
                )
            }
        }
        return out
    }

    /** "Download/Rechnungen/x.pdf" → root + entry; a bare root name → the root folder itself (entry = null). */
    private fun resolve(path: String): Pair<Root, Entry?>? {
        val parts = path.replace('\\', '/').trim('/').split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val root = roots.firstOrNull { it.name.equals(parts[0], ignoreCase = true) } ?: (if (roots.size == 1) roots[0] else null) ?: return null
        val rest = if (root.name.equals(parts[0], ignoreCase = true)) parts.drop(1) else parts
        var docId = DocumentsContract.getTreeDocumentId(root.tree)
        var entry: Entry? = null
        for (part in rest) {
            val next = children(root.tree, docId).firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
            entry = next; docId = next.docId
        }
        return root to entry
    }

    private fun list(path: String): String {
        if (path.isBlank()) return folders()
        val (root, entry) = resolve(path) ?: return "Nicht gefunden: $path. Freigegeben sind: ${roots.joinToString { it.name }}."
        if (entry != null && !entry.isDir) return describe(entry, path)
        val docId = entry?.docId ?: DocumentsContract.getTreeDocumentId(root.tree)
        val items = children(root.tree, docId).sortedWith(compareBy<Entry>({ !it.isDir }, { -it.modified }))
        if (items.isEmpty()) return "Der Ordner $path ist leer."
        return buildString {
            append("Inhalt von ").append(path.trim('/')).append(" (").append(items.size).append(" Einträge, neueste zuerst):\n")
            items.take(60).forEach { e -> append(if (e.isDir) "📁 " else "- ").append(e.name).append(if (e.isDir) "/" else "  " + meta(e)).append('\n') }
            if (items.size > 60) append("… und ").append(items.size - 60).append(" weitere\n")
        }
    }

    private fun search(query: String, path: String): String {
        val terms = query.lowercase(Locale.GERMANY).split(Regex("[\\s,;]+")).filter { it.length >= 2 }
        if (terms.isEmpty()) return "Fehler: \"begriff\" fehlt."
        val starts: List<Pair<Root, String>> = if (path.isBlank()) roots.map { it to DocumentsContract.getTreeDocumentId(it.tree) } else {
            val (root, entry) = resolve(path) ?: return "Nicht gefunden: $path"
            listOf(root to (entry?.docId ?: DocumentsContract.getTreeDocumentId(root.tree)))
        }
        val hits = ArrayList<Pair<String, Entry>>()
        var scanned = 0
        for ((root, startId) in starts) {
            val queue = ArrayDeque<Triple<String, String, Int>>() // docId, path, depth
            queue.add(Triple(startId, if (path.isBlank()) root.name else path.trim('/'), 0))
            while (queue.isNotEmpty() && scanned < MAX_SCAN && hits.size < 40) {
                val (id, p, depth) = queue.removeFirst()
                for (e in runCatching { children(root.tree, id) }.getOrDefault(emptyList())) {
                    scanned++
                    val full = "$p/${e.name}"
                    val lower = e.name.lowercase(Locale.GERMANY)
                    if (terms.all { lower.contains(it) }) hits += full to e
                    if (e.isDir && depth < MAX_DEPTH) queue.add(Triple(e.docId, full, depth + 1))
                }
            }
        }
        if (hits.isEmpty()) return "Keine Datei mit „$query“ im Namen gefunden (" + scanned + " Einträge durchsucht)."
        return buildString {
            append(hits.size).append(" Treffer für „").append(query).append("“:\n")
            hits.sortedByDescending { it.second.modified }.take(30).forEach { (p, e) -> append("- ").append(p).append(if (e.isDir) "/" else "  " + meta(e)).append('\n') }
        }
    }

    private suspend fun read(path: String): String {
        if (path.isBlank()) return "Fehler: \"pfad\" fehlt."
        val (root, entry) = resolve(path) ?: return "Nicht gefunden: $path. Tipp: erst datei_suche oder datei_liste benutzen."
        if (entry == null || entry.isDir) return list(path)
        val uri = DocumentsContract.buildDocumentUriUsingTree(root.tree, entry.docId)
        val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val text = when {
            entry.mime == "application/pdf" || ext == "pdf" || entry.mime.startsWith("image/") -> {
                val a = attachments.import(uri)
                runCatching { File(a.path).delete() }
                a.text
            }
            ext == "docx" -> docx(uri)
            entry.mime.startsWith("text/") || entry.mime.contains("json") || entry.mime.contains("xml") || ext in TEXT_EXT ->
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                    val buf = CharArray(READ_CHARS * 2); val n = r.read(buf); if (n > 0) String(buf, 0, n) else ""
                }.orEmpty()
            else -> return "Diesen Dateityp kann ich nicht lesen (${entry.mime.ifBlank { ext }}): $path. Lesbar sind Text, PDF, Word (.docx) und Fotos."
        }
        if (text.isBlank()) return "Die Datei $path enthält keinen lesbaren Text."
        val head = "Datei $path (" + meta(entry) + "):\n"
        return head + if (text.length > READ_CHARS) text.take(READ_CHARS) + "\n… (gekürzt, Datei ist länger)" else text
    }

    /** Text of a Word file (.docx = ZIP with word/document.xml). */
    private fun docx(uri: Uri): String {
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name == "word/document.xml") {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        return xml.replace(Regex("</w:p>"), "\n").replace(Regex("<w:tab/>"), "\t").replace(Regex("<[^>]+>"), "")
                            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                            .lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
                    }
                    e = zip.nextEntry
                }
            }
        }
        return ""
    }

    private fun describe(e: Entry, path: String) = "Datei $path  ${meta(e)}"

    private fun meta(e: Entry): String {
        val size = when {
            e.size < 0 -> ""
            e.size < 1024 -> "${e.size} B"
            e.size < 1024 * 1024 -> "${e.size / 1024} KB"
            else -> String.format(Locale.GERMANY, "%.1f MB", e.size / 1048576.0)
        }
        val date = if (e.modified > 0) SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(e.modified)) else ""
        return listOf(size, date).filter { it.isNotBlank() }.joinToString(", ")
    }
}
