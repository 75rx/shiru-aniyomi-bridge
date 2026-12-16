package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.lang.ref.WeakReference
import java.util.Locale

object BridgeActivityTracker {
    @Volatile
    var currentActivity: WeakReference<Activity>? = null
}

abstract class WebViewInterceptor(
    protected val context: Context,
    protected val defaultUserAgentProvider: () -> String,
) : Interceptor {

    private val initWebView by lazy {
        try {
            WebSettings.getDefaultUserAgent(context)
        } catch (_: Exception) {
        }
    }

    abstract fun shouldIntercept(response: Response): Boolean

    abstract fun intercept(chain: Interceptor.Chain, request: Request, response: Response): Response

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (!shouldIntercept(response)) {
            return response
        }
        if (!supportsWebView(context)) {
            return response
        }
        initWebView
        return intercept(chain, request, response)
    }

    fun parseHeaders(headers: Headers): Map<String, String> {
        return headers
            .filter { (name, value) -> isRequestHeaderSafe(name, value) }
            .groupBy(keySelector = { (name, _) -> name }) { (_, value) -> value }
            .mapValues { it.value.firstOrNull().orEmpty() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun createWebView(request: Request): WebView {
        val webViewContext = BridgeActivityTracker.currentActivity?.get() ?: context
        return WebView(webViewContext).apply {
            with(settings) {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
                setSupportMultipleWindows(true)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }
            try {
                CookieManager.getInstance().acceptThirdPartyCookies(this)
            } catch (_: Throwable) {
            }
            settings.userAgentString = request.header("User-Agent") ?: defaultUserAgentProvider()
        }
    }

    private fun supportsWebView(context: Context): Boolean {
        try {
            CookieManager.getInstance()
        } catch (_: Throwable) {
            return false
        }
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)
    }

    private fun isRequestHeaderSafe(nameInput: String, valueInput: String): Boolean {
        val name = nameInput.lowercase(Locale.ENGLISH)
        val value = valueInput.lowercase(Locale.ENGLISH)
        if (name in unsafeHeaderNames || name.startsWith("proxy-")) return false
        if (name == "connection" && value == "upgrade") return false
        return true
    }

    companion object {
        private val unsafeHeaderNames = listOf(
            "content-length", "host", "trailer", "te", "upgrade",
            "cookie2", "keep-alive", "transfer-encoding", "set-cookie",
        )
    }
}
