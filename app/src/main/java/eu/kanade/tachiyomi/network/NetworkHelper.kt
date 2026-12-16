package eu.kanade.tachiyomi.network

import android.content.Context
import android.webkit.WebSettings
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.IgnoreGzipInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.brotli.BrotliInterceptor
import java.io.File
import java.util.concurrent.TimeUnit

class NetworkHelper(
    context: Context,
) {
    companion object {
        @Volatile
        private var resolvedUa: String? = null

        fun defaultUserAgentProvider(): String {
            return resolvedUa
                ?: "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }

        internal fun initUserAgent(context: Context) {
            if (resolvedUa != null) return
            try {
                val raw = WebSettings.getDefaultUserAgent(context)
                resolvedUa = raw
                    .replace("; wv)", ")")
                    .replace(" Version/[\\d.]+ ".toRegex(), " ")
            } catch (_: Throwable) {
            }
        }
    }

    fun defaultUserAgentProvider(): String = Companion.defaultUserAgentProvider()

    val cookieJar = AndroidCookieJar()

    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .cache(
            Cache(
                directory = File(context.cacheDir, "network_cache"),
                maxSize = 10L * 1024 * 1024,
            ),
        )
        .addInterceptor(UncaughtExceptionInterceptor())
        .addInterceptor(CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider))
        .addInterceptor { chain ->
            try {
                BrotliInterceptor.intercept(chain)
            } catch (_: Throwable) {
                chain.proceed(chain.request())
            }
        }
        .addInterceptor(IgnoreGzipInterceptor())
        .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
        .build()

    val nonCloudflareClient: OkHttpClient = client

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient = client
}
