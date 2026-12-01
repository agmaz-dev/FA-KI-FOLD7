package de.foldki.app.files

import android.content.Context
import android.net.Uri
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import de.foldki.app.data.Attachments
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Ab 4.11.1: Google Drive of the user (Drive REST API v3, sign-in with Google on the phone).
 * Reading runs at once; renaming, writing, moving, new folders and deleting (to the trash) after the user's approval –
 * or at once when the user switched on "Ohne Nachfrage" ([autoApprove]).
 * Needs an OAuth client of type "Android" in the user's Google Cloud project (package de.foldki.app + SHA-1 of the
 * sideload key) – without it Google refuses the sign-in.
 */
class DriveTools(
    private val context: Context,
    private val attachments: Attachments,
    private val autoApprove: Boolean = false,
    /** The last answer of the chat as PDF (name, file) – for "drive_hochladen" with quelle = "letzte_pdf". */
    private val lastPdf: (() -> Pair<String, File>?)? = null,
    /** Shared phone folders – for "drive_hochladen" with a phone path. */
    private val folders: FolderTools? = null,
) {
    class AuthNeeded : Exception("Google Drive ist nicht verbunden. Bitte unter Einstellungen → Werkzeuge → Google Drive auf „Verbinden“ tippen.")

    companion object {
        const val PREFIX = "drive_"
        const val READ_CHARS = 4000
        const val SCOPE = "https://www.googleapis.com/auth/drive"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FOLDER = "application/vnd.google-apps.folder"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()

        val SPECS = listOf(
            "drive_suche (begriff, nur_pdf?)" to "sucht Dateien im Google Drive nach Name und Inhalt; nur_pdf=true nur PDFs",
            "drive_liste (ordner_id?)" to "listet einen Ordner (ohne ordner_id: Hauptordner „Meine Ablage“)",
            "drive_lesen (id)" to "liest den Text einer Datei (PDF, Google Docs/Tabellen, Text, Word, Fotos)",
            "drive_umbenennen (id, name)" to "benennt eine Datei um (mit Freigabe)",
            "drive_schreiben (name, inhalt, ordner_id?, als_google_doc?)" to "legt eine neue Textdatei an (mit Freigabe)",
            "drive_aktualisieren (id, inhalt)" to "ersetzt den Inhalt einer Textdatei (mit Freigabe)",
            "drive_verschieben (id, ordner_id)" to "verschiebt eine Datei in einen Ordner (mit Freigabe)",
            "drive_ordner_erstellen (name, ordner_id?)" to "legt einen neuen Ordner an (mit Freigabe)",
            "drive_loeschen (id)" to "legt eine Datei oder einen Ordner in den Papierkorb (30 Tage wiederherstellbar)",
            "drive_kopieren (id, name?, ordner_id?)" to "kopiert eine Datei",
            "drive_hochladen (quelle, ordner_id?, name?)" to "lädt hoch: quelle=\"letzte_pdf\" (letzte Antwort als PDF) oder ein Pfad aus den Handy-Ordnern",
            "drive_teilen (id, email, rolle?)" to "teilt mit einer E-Mail-Adresse; rolle = leser, kommentator oder bearbeiter",
            "drive_freigaben (id)" to "zeigt, mit wem eine Datei geteilt ist",
            "drive_freigabe_entfernen (id, freigabe_id)" to "nimmt eine Freigabe zurück",
            "drive_zuletzt" to "zeigt die zuletzt geänderten Dateien",
            "drive_versionen (id)" to "zeigt ältere Versionen einer Datei",
            "drive_geteilte_ablagen" to "listet geteilte Ablagen (Team-Drives); deren id geht als ordner_id",
        )
        val WRITE = setOf("drive_umbenennen", "drive_schreiben", "drive_aktualisieren", "drive_verschieben", "drive_ordner_erstellen", "drive_loeschen",
            "drive_kopieren", "drive_hochladen", "drive_teilen", "drive_freigabe_entfernen")

        fun request(): AuthorizationRequest = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

        private fun q(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }

    /** Access token without a dialog (Play services keeps it fresh); a needed dialog is shown on the Drive settings page. */
    private fun token(): String {
        val r = Tasks.await(Identity.getAuthorizationClient(context).authorize(request()), 30, TimeUnit.SECONDS)
        if (r.hasResolution()) throw AuthNeeded()
        return r.accessToken ?: throw AuthNeeded()
    }

    private fun http(method: String, url: String, body: okhttp3.RequestBody? = null): okhttp3.Response {
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${token()}")
            .method(method, body ?: if (method == "GET" || method == "DELETE") null else "".toRequestBody(JSON_TYPE)).build()
        return client.newCall(req).execute()
    }

    private fun text(method: String, url: String, body: okhttp3.RequestBody? = null): String = http(method, url, body).use { r ->
        val t = r.body.string()
        if (r.code == 401) throw AuthNeeded()
        if (r.code >= 400) throw IllegalStateException("Google Drive meldet ${r.code}: " + t.take(300))
        t
    }

    /** Runs one tool call. Writing tools only after [approve]. */
    suspend fun run(
        name: String, call: JSONObject, onText: suspend (String) -> Unit,
        approve: suspend (title: String, details: String) -> Boolean,
    ): String = try {
        if (name in WRITE) {
            val (title, details) = describe(name, call)
            if (autoApprove) {
                onText("☁ $title\n")
                write(name, call)
            } else if (!approve(title, details)) {
                onText("⛔ Abgelehnt: $title\n")
                "Der Nutzer hat das NICHT freigegeben. Nicht ausführen. Frag ihn kurz, was er anders möchte, und hör dann auf."
            } else {
                onText("✅ Freigegeben: $title\n")
                write(name, call)
            }
        } else when (name) {
            "drive_suche" -> { val b = call.optString("begriff"); onText("☁ Drive-Suche: $b\n"); search(b, call.optBoolean("nur_pdf")) }
            "drive_liste" -> { onText("☁ Drive-Ordner ansehen\n"); list(call.optString("ordner_id").ifBlank { "root" }) }
            "drive_lesen" -> { onText("☁ Drive: Datei lesen\n"); read(call.optString("id")) }
            "drive_zuletzt" -> { onText("☁ Drive: zuletzt geändert\n"); recent() }
            "drive_freigaben" -> { onText("☁ Drive: Freigaben ansehen\n"); permissions(call.optString("id")) }
            "drive_versionen" -> { onText("☁ Drive: Versionen ansehen\n"); revisions(call.optString("id")) }
            "drive_geteilte_ablagen" -> { onText("☁ Drive: geteilte Ablagen\n"); sharedDrives() }
            else -> "Fehler: Werkzeug \"$name\" gibt es nicht."
        }
    } catch (e: AuthNeeded) {
        e.message.orEmpty()
    }

    private fun line(f: JSONObject): String {
        val mime = f.optString("mimeType")
        val kind = when {
            mime == FOLDER -> "Ordner"; mime == "application/pdf" -> "PDF"; mime.contains("google-apps.document") -> "Google Doc"
            mime.contains("google-apps.spreadsheet") -> "Google Tabelle"; mime.startsWith("image/") -> "Bild"; else -> mime.substringAfterLast('/')
        }
        val date = f.optString("modifiedTime").take(10).split('-').reversed().joinToString(".")
        return "- ${f.optString("name")}  ($kind, $date, id: ${f.optString("id")})"
    }

    private fun files(query: String, order: Boolean, orderBy: String = "folder,modifiedTime desc"): JSONArray {
        val url = "$API/files?pageSize=30&supportsAllDrives=true&includeItemsFromAllDrives=true" +
            "&corpora=allDrives&fields=" + enc("files(id,name,mimeType,modifiedTime,size)") + "&q=" + enc(query) +
            (if (order || orderBy != "folder,modifiedTime desc") "&orderBy=" + enc(orderBy) else "")
        return JSONObject(text("GET", url)).optJSONArray("files") ?: JSONArray()
    }

    private fun search(term: String, onlyPdf: Boolean): String {
        if (term.isBlank()) return "Fehler: \"begriff\" fehlt."
        val t = q(term.trim())
        val pdf = if (onlyPdf) " and mimeType = 'application/pdf'" else ""
        val a = files("(name contains '$t' or fullText contains '$t') and trashed = false$pdf", order = false)
        if (a.length() == 0) return "Im Google Drive nichts zu „$term“ gefunden."
        return buildString {
            append(a.length()).append(" Treffer im Google Drive für „").append(term).append("“:\n")
            for (i in 0 until a.length()) append(line(a.getJSONObject(i))).append('\n')
        }
    }

    private fun list(folder: String): String {
        val a = files("'${q(folder)}' in parents and trashed = false", order = true)
        if (a.length() == 0) return "Der Ordner ist leer."
        return buildString {
            append("Inhalt (").append(a.length()).append(" Einträge, Ordner zuerst, dann neueste):\n")
            for (i in 0 until a.length()) append(line(a.getJSONObject(i))).append('\n')
        }
    }

    private fun recent(): String {
        val a = files("trashed = false and mimeType != '$FOLDER'", order = false, orderBy = "modifiedTime desc")
        if (a.length() == 0) return "Keine Dateien gefunden."
        return buildString {
            append("Zuletzt geänderte Dateien:\n")
            for (i in 0 until a.length()) append(line(a.getJSONObject(i))).append('\n')
        }
    }

    private fun permissions(id: String): String {
        if (id.isBlank()) return "Fehler: \"id\" fehlt."
        val a = JSONObject(text("GET", "$API/files/${enc(id)}/permissions?supportsAllDrives=true&fields=" +
            enc("permissions(id,type,role,emailAddress,displayName,domain)"))).optJSONArray("permissions") ?: JSONArray()
        if (a.length() == 0) return "Keine Freigaben."
        return buildString {
            append("Freigaben:\n")
            for (i in 0 until a.length()) {
                val p = a.getJSONObject(i)
                val who = p.optString("emailAddress").ifBlank { p.optString("displayName").ifBlank { if (p.optString("type") == "anyone") "jeder mit dem Link" else p.optString("domain") } }
                val role = when (p.optString("role")) { "owner" -> "Eigentümer"; "writer" -> "Bearbeiter"; "commenter" -> "Kommentator"; "reader" -> "Leser"; else -> p.optString("role") }
                append("- ").append(who).append(": ").append(role).append(" (freigabe_id: ").append(p.optString("id")).append(")\n")
            }
        }
    }

    private fun revisions(id: String): String {
        if (id.isBlank()) return "Fehler: \"id\" fehlt."
        val a = JSONObject(text("GET", "$API/files/${enc(id)}/revisions?fields=" +
            enc("revisions(id,modifiedTime,size,lastModifyingUser(displayName))"))).optJSONArray("revisions") ?: JSONArray()
        if (a.length() == 0) return "Keine älteren Versionen (oder der Dateityp hat keine)."
        return buildString {
            append(a.length()).append(" Versionen (älteste zuerst):\n")
            for (i in 0 until a.length()) {
                val r = a.getJSONObject(i)
                append("- ").append(r.optString("modifiedTime").take(16).replace('T', ' '))
                r.optJSONObject("lastModifyingUser")?.optString("displayName")?.takeIf { it.isNotBlank() }?.let { append(" von ").append(it) }
                append(" (version_id: ").append(r.optString("id")).append(")\n")
            }
        }
    }

    private fun sharedDrives(): String {
        val a = JSONObject(text("GET", "$API/drives?pageSize=50&fields=" + enc("drives(id,name)"))).optJSONArray("drives") ?: JSONArray()
        if (a.length() == 0) return "Keine geteilten Ablagen."
        return buildString {
            append("Geteilte Ablagen:\n")
            for (i in 0 until a.length()) { val d = a.getJSONObject(i); append("- ").append(d.optString("name")).append(" (id: ").append(d.optString("id")).append(")\n") }
        }
    }

    private suspend fun read(id: String): String {
        if (id.isBlank()) return "Fehler: \"id\" fehlt (erst drive_suche oder drive_liste benutzen)."
        val meta = JSONObject(text("GET", "$API/files/${enc(id)}?supportsAllDrives=true&fields=" + enc("id,name,mimeType,size")))
        val name = meta.optString("name"); val mime = meta.optString("mimeType")
        val content: String = when {
            mime == FOLDER -> return list(id)
            mime.contains("google-apps.document") || mime.contains("google-apps.presentation") ->
                text("GET", "$API/files/${enc(id)}/export?mimeType=" + enc("text/plain"))
            mime.contains("google-apps.spreadsheet") -> text("GET", "$API/files/${enc(id)}/export?mimeType=" + enc("text/csv"))
            mime.startsWith("application/vnd.google-apps") -> return "Diesen Google-Dateityp kann ich nicht lesen: $name"
            mime == "application/pdf" || mime.startsWith("image/") -> {
                val f = File(context.cacheDir, "drive_" + System.currentTimeMillis() + if (mime == "application/pdf") ".pdf" else ".jpg")
                try {
                    download(id, f)
                    val a = attachments.import(Uri.fromFile(f))
                    runCatching { File(a.path).delete() }
                    a.text
                } finally { f.delete() }
            }
            name.endsWith(".docx", ignoreCase = true) -> {
                val f = File(context.cacheDir, "drive_" + System.currentTimeMillis() + ".docx")
                try { download(id, f); Docx.text(f.inputStream()) } finally { f.delete() }
            }
            mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") -> text("GET", "$API/files/${enc(id)}?alt=media&supportsAllDrives=true")
            else -> return "Diesen Dateityp kann ich nicht lesen ($mime): $name"
        }
        if (content.isBlank()) return "Die Datei „$name“ enthält keinen lesbaren Text."
        return "Datei „$name“ (id: $id):\n" + if (content.length > READ_CHARS) content.take(READ_CHARS) + "\n… (gekürzt)" else content
    }

    private fun download(id: String, to: File) {
        http("GET", "$API/files/${enc(id)}?alt=media&supportsAllDrives=true").use { r ->
            if (r.code == 401) throw AuthNeeded()
            if (r.code >= 400) throw IllegalStateException("Google Drive meldet ${r.code} beim Herunterladen")
            r.body.byteStream().use { input -> to.outputStream().use { input.copyTo(it) } }
        }
    }

    private fun describe(name: String, c: JSONObject): Pair<String, String> = when (name) {
        "drive_umbenennen" -> "Drive: umbenennen" to "Datei-ID: ${c.optString("id")}\nNeuer Name: ${c.optString("name")}"
        "drive_schreiben" -> "Drive: neue Datei „${c.optString("name")}“" to c.optString("inhalt").take(4000)
        "drive_aktualisieren" -> "Drive: Inhalt ersetzen" to "Datei-ID: ${c.optString("id")}\n\n" + c.optString("inhalt").take(4000)
        "drive_verschieben" -> "Drive: verschieben" to "Datei-ID: ${c.optString("id")}\nZiel-Ordner-ID: ${c.optString("ordner_id")}"
        "drive_kopieren" -> "Drive: kopieren" to "Datei-ID: ${c.optString("id")}\nNeuer Name: ${c.optString("name").ifBlank { "(Kopie)" }}"
        "drive_hochladen" -> "Drive: hochladen" to "Quelle: ${c.optString("quelle")}\nZiel-Ordner: ${c.optString("ordner_id").ifBlank { "Meine Ablage" }}"
        "drive_teilen" -> "Drive: teilen mit ${c.optString("email")}" to "Datei-ID: ${c.optString("id")}\nRolle: ${c.optString("rolle").ifBlank { "leser" }}"
        "drive_freigabe_entfernen" -> "Drive: Freigabe entfernen" to "Datei-ID: ${c.optString("id")}\nFreigabe-ID: ${c.optString("freigabe_id")}"
        "drive_loeschen" -> "Drive: in den Papierkorb" to "Datei-/Ordner-ID: ${c.optString("id")}\n(30 Tage im Papierkorb wiederherstellbar)"
        else -> "Drive: neuer Ordner „${c.optString("name")}“" to "im Ordner: ${c.optString("ordner_id").ifBlank { "Meine Ablage" }}"
    }

    private fun write(name: String, c: JSONObject): String {
        val id = c.optString("id")
        return when (name) {
            "drive_umbenennen" -> {
                val n = c.optString("name").ifBlank { return "Fehler: \"name\" fehlt." }
                val r = JSONObject(text("PATCH", "$API/files/${enc(id)}?supportsAllDrives=true&fields=id,name", JSONObject().put("name", n).toString().toRequestBody(JSON_TYPE)))
                "Umbenannt in „${r.optString("name")}“."
            }
            "drive_ordner_erstellen" -> {
                val meta = JSONObject().put("name", c.optString("name").ifBlank { return "Fehler: \"name\" fehlt." }).put("mimeType", FOLDER)
                c.optString("ordner_id").takeIf { it.isNotBlank() }?.let { meta.put("parents", JSONArray().put(it)) }
                val r = JSONObject(text("POST", "$API/files?supportsAllDrives=true&fields=id,name", meta.toString().toRequestBody(JSON_TYPE)))
                "Ordner „${r.optString("name")}“ angelegt (id: ${r.optString("id")})."
            }
            "drive_verschieben" -> {
                val target = c.optString("ordner_id").ifBlank { return "Fehler: \"ordner_id\" fehlt." }
                val parents = JSONObject(text("GET", "$API/files/${enc(id)}?supportsAllDrives=true&fields=parents")).optJSONArray("parents")
                val old = (0 until (parents?.length() ?: 0)).joinToString(",") { parents!!.getString(it) }
                text("PATCH", "$API/files/${enc(id)}?supportsAllDrives=true&addParents=${enc(target)}&removeParents=${enc(old)}&fields=id",
                    "{}".toRequestBody(JSON_TYPE))
                "Verschoben."
            }
            "drive_schreiben" -> {
                val fileName = c.optString("name").ifBlank { return "Fehler: \"name\" fehlt." }
                val meta = JSONObject().put("name", fileName)
                if (c.optBoolean("als_google_doc")) meta.put("mimeType", "application/vnd.google-apps.document")
                c.optString("ordner_id").takeIf { it.isNotBlank() }?.let { meta.put("parents", JSONArray().put(it)) }
                val r = JSONObject(text("POST", "$UPLOAD?uploadType=multipart&supportsAllDrives=true&fields=id,name", multipart(meta, c.optString("inhalt"))))
                "Datei „${r.optString("name")}“ angelegt (id: ${r.optString("id")})."
            }
            "drive_kopieren" -> {
                val meta = JSONObject()
                c.optString("name").takeIf { it.isNotBlank() }?.let { meta.put("name", it) }
                c.optString("ordner_id").takeIf { it.isNotBlank() }?.let { meta.put("parents", JSONArray().put(it)) }
                val r = JSONObject(text("POST", "$API/files/${enc(id)}/copy?supportsAllDrives=true&fields=id,name", meta.toString().toRequestBody(JSON_TYPE)))
                "Kopie „${r.optString("name")}“ angelegt (id: ${r.optString("id")})."
            }
            "drive_hochladen" -> upload(c)
            "drive_teilen" -> {
                val email = c.optString("email").ifBlank { return "Fehler: \"email\" fehlt." }
                val role = when (c.optString("rolle").lowercase()) { "bearbeiter", "writer", "schreiben" -> "writer"; "kommentator", "commenter" -> "commenter"; else -> "reader" }
                text("POST", "$API/files/${enc(id)}/permissions?supportsAllDrives=true&sendNotificationEmail=true",
                    JSONObject().put("type", "user").put("role", role).put("emailAddress", email).toString().toRequestBody(JSON_TYPE))
                "Geteilt mit $email (" + when (role) { "writer" -> "Bearbeiter"; "commenter" -> "Kommentator"; else -> "Leser" } + ")."
            }
            "drive_freigabe_entfernen" -> {
                val pid = c.optString("freigabe_id").ifBlank { return "Fehler: \"freigabe_id\" fehlt (erst drive_freigaben)." }
                text("DELETE", "$API/files/${enc(id)}/permissions/${enc(pid)}?supportsAllDrives=true")
                "Freigabe entfernt."
            }
            "drive_loeschen" -> {
                val r = JSONObject(text("PATCH", "$API/files/${enc(id)}?supportsAllDrives=true&fields=id,name",
                    JSONObject().put("trashed", true).toString().toRequestBody(JSON_TYPE)))
                "„${r.optString("name")}“ liegt im Papierkorb (30 Tage wiederherstellbar)."
            }
            "drive_aktualisieren" -> {
                text("PATCH", "$UPLOAD/${enc(id)}?uploadType=media&supportsAllDrives=true&fields=id",
                    c.optString("inhalt").toRequestBody("text/plain; charset=utf-8".toMediaType()))
                "Inhalt ersetzt."
            }
            else -> "Fehler: Werkzeug \"$name\" gibt es nicht."
        }
    }

    /** Uploads the last answer as PDF ("letzte_pdf") or a file from the shared phone folders. */
    private fun upload(c: JSONObject): String {
        val source = c.optString("quelle").trim()
        val (fileName, mime, bytes) = if (source.isBlank() || source.equals("letzte_pdf", true) || source.contains("letzte", true)) {
            val (n, f) = lastPdf?.invoke() ?: return "Fehler: Im Chat gibt es keine Antwort, aus der ich eine PDF machen kann."
            Triple(n, "application/pdf", f.readBytes())
        } else {
            val ft = folders ?: return "Fehler: Es sind keine Handy-Ordner freigegeben."
            ft.bytes(source) ?: return "Nicht gefunden in den Handy-Ordnern: $source"
        }
        val meta = JSONObject().put("name", c.optString("name").ifBlank { fileName })
        c.optString("ordner_id").takeIf { it.isNotBlank() }?.let { meta.put("parents", JSONArray().put(it)) }
        val body = okhttp3.MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON_TYPE))
            .addPart(bytes.toRequestBody(mime.toMediaType()))
            .build()
        val r = JSONObject(text("POST", "$UPLOAD?uploadType=multipart&supportsAllDrives=true&fields=id,name", body))
        return "Hochgeladen: „${r.optString("name")}“ (id: ${r.optString("id")})."
    }

    private fun multipart(meta: JSONObject, content: String): okhttp3.RequestBody {
        val b = "foldki" + System.nanoTime()
        val body = "--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$b\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n$content\r\n--$b--"
        return body.toRequestBody("multipart/related; boundary=$b".toMediaType())
    }
}
