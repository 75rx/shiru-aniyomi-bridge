package eu.kanade.tachiyomi.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@Suppress("unused", "UNCHECKED_CAST")
class JavaScriptEngine(private val context: Context) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun <T> evaluate(script: String): T = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String?>()
        val webView = WebView(context)
        try {
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            val wrapped = "(function(){ return (function(){ $script })(); })()"
            webView.evaluateJavascript(wrapped) { result ->
                deferred.complete(result)
            }
            val raw = deferred.await()
            parseResult<T>(raw)
        } finally {
            Handler(Looper.getMainLooper()).post {
                webView.destroy()
            }
        }
    }

    private fun <T> parseResult(raw: String?): T {
        if (raw == null || raw == "null" || raw == "undefined") {
            return "" as T
        }
        if (raw.startsWith("\"") && raw.endsWith("\"")) {
            return Json.decodeFromString<String>(raw) as T
        }
        raw.toIntOrNull()?.let { return it as T }
        raw.toLongOrNull()?.let { return it as T }
        raw.toDoubleOrNull()?.let { return it as T }
        if (raw == "true") return true as T
        if (raw == "false") return false as T
        return raw as T
    }
}
