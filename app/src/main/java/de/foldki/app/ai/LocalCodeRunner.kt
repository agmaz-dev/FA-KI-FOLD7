package de.foldki.app.ai

import android.content.Context
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** No app objects, credentials, files or network bridge are passed into the isolated JS process. */
object LocalCodeRunner {
    private val block = Regex("(?im)^ {0,3}`{3,}(?:javascript|js)[ \\t]*\\r?\\n([\\s\\S]*?)^ {0,3}`{3,}[ \\t]*$")
    fun extract(text: String): String? = block.find(text)?.groupValues?.get(1)?.takeIf { it.isNotBlank() && it.length <= 24000 }
    fun requested(prompt: String): Boolean = Regex("(?i)\\b(javascript|js)\\b").containsMatchIn(prompt) &&
        Regex("(?i)\\b(ergebnis\\w*|ausführ\\w*|ausfuehr\\w*|testfälle|testfaelle|test\\w*|prüf\\w*|pruef\\w*|überprüf\\w*|check\\w*|läuft|laeuft|execute|run)\\b").containsMatchIn(prompt)

    suspend fun run(context: Context, source: String): String = withContext(Dispatchers.IO) {
        if (!JavaScriptSandbox.isSupported()) return@withContext "Nicht ausgeführt: JavaScript-Sandbox auf diesem Gerät nicht verfügbar."
        try {
            val sandbox = JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).get(5, TimeUnit.SECONDS)
            try {
                val isolate = sandbox.createIsolate()
                try {
                    val script = """
                        (() => {
                          const lines = [];
                          const stringify = JSON.stringify.bind(JSON);
                          const format = x => typeof x === 'string' ? x : (stringify(x) ?? String(x));
                          globalThis.console = Object.freeze({
                            log: (...args) => { if (lines.length < 80) lines.push(args.map(format).join(' ').slice(0, 1000)); },
                            error: (...args) => { if (lines.length < 80) lines.push(args.map(format).join(' ').slice(0, 1000)); }
                          });
                          try {
                            const result = (0, eval)(${JSONObject.quote(source)});
                            return stringify({ok:true, output:lines.join('\n') || (result === undefined ? '(keine Ausgabe)' : format(result))});
                          } catch (e) {
                            return stringify({ok:false, output:lines.join('\n'), error:String(e).slice(0,1000)});
                          }
                        })()
                    """.trimIndent()
                    val result = JSONObject(isolate.evaluateJavaScriptAsync(script).get(3, TimeUnit.SECONDS))
                    val output = result.optString("output").take(6000)
                    if (result.optBoolean("ok")) "Ausgabe:\n" + output
                    else "JavaScript-Fehler: " + result.optString("error").take(1000) + "\n" + output
                } finally { isolate.close() }
            } finally { sandbox.close() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { "Ausführung nicht abgeschlossen: " + (e.cause?.message ?: e.message ?: e.javaClass.simpleName).take(300) }
    }
}
