package eu.kanade.tachiyomi.network.interceptor

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class IgnoreGzipInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val newRequest = chain.request().newBuilder()
            .removeHeader("Accept-Encoding")
            .build()
        return chain.proceed(newRequest)
    }
}

class UncaughtExceptionInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        return try {
            chain.proceed(chain.request())
        } catch (e: Exception) {
            if (e is IOException) throw e
            throw IOException(e)
        }
    }
}

class UserAgentInterceptor(
    private val defaultUserAgentProvider: () -> String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        return if (originalRequest.header("User-Agent").isNullOrEmpty()) {
            val newRequest = originalRequest.newBuilder()
                .removeHeader("User-Agent")
                .addHeader("User-Agent", defaultUserAgentProvider())
                .build()
            chain.proceed(newRequest)
        } else {
            chain.proceed(originalRequest)
        }
    }
}

private class SimpleRateLimitInterceptor(
    private val hostFilter: String?,
    private val permits: Int,
    private val periodMillis: Long,
) : Interceptor {
    private val timestamps = ArrayDeque<Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (hostFilter != null && request.url.host != hostFilter) {
            return chain.proceed(request)
        }
        if (permits <= 0 || periodMillis <= 0L) {
            return chain.proceed(request)
        }

        val waitMs = synchronized(timestamps) {
            val now = System.currentTimeMillis()
            while (timestamps.isNotEmpty() && now - timestamps.first() >= periodMillis) {
                timestamps.removeFirst()
            }
            if (timestamps.size < permits) {
                timestamps.addLast(now)
                0L
            } else {
                val nextAvailable = timestamps.first() + periodMillis
                (nextAvailable - now).coerceAtLeast(1L)
            }
        }
        if (waitMs > 0L) {
            try {
                Thread.sleep(waitMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            synchronized(timestamps) {
                timestamps.addLast(System.currentTimeMillis())
            }
        }
        return chain.proceed(request)
    }
}

private val hostLimiters = ConcurrentHashMap<String, SimpleRateLimitInterceptor>()

@Suppress("unused")
fun OkHttpClient.Builder.rateLimit(
    permits: Int,
    period: Long = 1,
    unit: TimeUnit = TimeUnit.SECONDS,
): OkHttpClient.Builder = addInterceptor(
    SimpleRateLimitInterceptor(null, permits, unit.toMillis(period)),
)

@Suppress("unused")
fun OkHttpClient.Builder.rateLimit(
    permits: Int,
    period: Duration = 1.seconds,
): OkHttpClient.Builder = addInterceptor(
    SimpleRateLimitInterceptor(null, permits, period.inWholeMilliseconds),
)

@Suppress("unused")
fun OkHttpClient.Builder.rateLimitHost(
    httpUrl: HttpUrl,
    permits: Int,
    period: Long = 1,
    unit: TimeUnit = TimeUnit.SECONDS,
): OkHttpClient.Builder {
    val interceptor = hostLimiters.getOrPut("${httpUrl.host}:$permits:${unit.toMillis(period)}") {
        SimpleRateLimitInterceptor(httpUrl.host, permits, unit.toMillis(period))
    }
    return addInterceptor(interceptor)
}

@Suppress("unused")
fun OkHttpClient.Builder.rateLimitHost(
    httpUrl: HttpUrl,
    permits: Int,
    period: Duration = 1.seconds,
): OkHttpClient.Builder {
    val interceptor = hostLimiters.getOrPut("${httpUrl.host}:$permits:${period.inWholeMilliseconds}") {
        SimpleRateLimitInterceptor(httpUrl.host, permits, period.inWholeMilliseconds)
    }
    return addInterceptor(interceptor)
}

@Suppress("unused")
fun OkHttpClient.Builder.rateLimitHost(
    url: String,
    permits: Int,
    period: Duration = 1.seconds,
): OkHttpClient.Builder = rateLimitHost(url.toHttpUrl(), permits, period)
