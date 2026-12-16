package com.shiru.aniyomibridge.server

import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.ExtensionBridge
import com.shiru.aniyomibridge.runtime.NormalizedSourceDto
import eu.kanade.tachiyomi.network.NetworkHelper
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Serializable
data class HealthResponse(
    val status: String,
    val port: Int,
    val activeSources: Int,
    val version: String = "1.0.2",
)

@Serializable
data class ErrorResponse(
    val error: String,
)

class BridgeHttpServer(
    private val extensionManager: ExtensionBridge,
    private val proxyClientProvider: () -> OkHttpClient = {
        Injekt.get<NetworkHelper>().nonCloudflareClient
    },
) {
    private var ipv4Server: EmbeddedServer<*, *>? = null
    private var ipv6Server: EmbeddedServer<*, *>? = null

    fun startWithFallback(preferredPort: Int): Int {
        val candidates = buildList {
            add(preferredPort)
            for (offset in 1..20) {
                val p = preferredPort + offset
                if (p <= 65535) add(p)
            }
            for (p in 18765..18785) {
                if (p != preferredPort) add(p)
            }
        }.distinct()

        for (candidate in candidates) {
            if (isLoopbackPortAvailable(candidate)) {
                if (candidate != preferredPort) {
                    BridgeLogger.warn(
                        "Server",
                        "Port $preferredPort is already in use; falling back to port $candidate",
                    )
                }
                start(candidate)
                return candidate
            }
        }
        throw IllegalStateException("No available loopback port near $preferredPort or 18765")
    }

    fun start(port: Int) {
        stop()
        val primary = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            configureBridgeRoutes(
                extensionManager = extensionManager,
                port = port,
                proxyClientProvider = proxyClientProvider,
            )
        }
        primary.start(wait = false)
        ipv4Server = primary

        // Best-effort IPv6 loopback binding so http://localhost:<port> also resolves on ::1-first devices.
        val secondary = if (isIpv6LoopbackSupported() && isIpv6PortAvailable(port)) {
            try {
                embeddedServer(CIO, host = "::1", port = port) {
                    configureBridgeRoutes(
                        extensionManager = extensionManager,
                        port = port,
                        proxyClientProvider = proxyClientProvider,
                    )
                }.also { it.start(wait = false) }
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        ipv6Server = secondary

        val boundAddrs = if (secondary != null) "127.0.0.1 and [::1]" else "127.0.0.1"
        BridgeLogger.info("Server", "Ktor CIO server listening on $boundAddrs port $port")
    }

    fun stop() {
        val v4 = ipv4Server
        val v6 = ipv6Server
        ipv4Server = null
        ipv6Server = null
        listOfNotNull(v4, v6).forEach { srv ->
            try {
                srv.stop(250, 1000)
            } catch (_: Throwable) {
            }
        }
        if (v4 != null || v6 != null) {
            BridgeLogger.info("Server", "Ktor CIO server stopped")
        }
    }

    companion object {
        internal val proxyJsonParser = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        private fun isLoopbackPortAvailable(port: Int): Boolean {
            return try {
                val addr = java.net.InetAddress.getByName("127.0.0.1")
                java.nio.channels.ServerSocketChannel.open().use { channel ->
                    channel.socket().reuseAddress = true
                    channel.bind(java.net.InetSocketAddress(addr, port))
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun isIpv6PortAvailable(port: Int): Boolean {
            return try {
                val addr = java.net.InetAddress.getByName("::1")
                java.nio.channels.ServerSocketChannel.open().use { channel ->
                    channel.socket().reuseAddress = true
                    channel.bind(java.net.InetSocketAddress(addr, port))
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun isIpv6LoopbackSupported(): Boolean {
            return try {
                val addr = java.net.InetAddress.getByName("::1")
                java.nio.channels.ServerSocketChannel.open().use { channel ->
                    channel.bind(java.net.InetSocketAddress(addr, 0))
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }

        fun resolveLoopbackBaseUrl(hostHeader: String?, port: Int): String {
            val rawHost = hostHeader?.trim()?.lowercase().orEmpty()
            val hostname = when {
                rawHost.startsWith("[::1]") -> "[::1]"
                rawHost.startsWith("127.0.0.1") -> "127.0.0.1"
                rawHost.startsWith("localhost") -> "localhost"
                else -> "localhost"
            }
            return "http://$hostname:$port"
        }
    }
}

fun Application.configureBridgeRoutes(
    extensionManager: ExtensionBridge,
    port: Int,
    proxyClientProvider: () -> OkHttpClient = {
        Injekt.get<NetworkHelper>().nonCloudflareClient
    },
) {
    install(ContentNegotiation) {
        json(BridgeHttpServer.proxyJsonParser)
    }

    // Permissive loopback CORS + Chromium Private Network Access handler.
    // Runs before routing so preflight OPTIONS with Cache-Control / Pragma (e.g. Shiru's
    // fetch(url, { cache: 'reload' })) or Origin: null (Blob WebWorkers) never 403.
    intercept(ApplicationCallPipeline.Plugins) {
        val reqOrigin = call.request.headers[HttpHeaders.Origin]
        call.response.header(HttpHeaders.AccessControlAllowOrigin, "*")
        call.response.header("Access-Control-Allow-Private-Network", "true")
        call.response.header(
            HttpHeaders.AccessControlExposeHeaders,
            "Content-Range, Content-Length, Accept-Ranges, Content-Type",
        )

        if (call.request.local.method == HttpMethod.Options) {
            val requestedHeaders = call.request.headers[HttpHeaders.AccessControlRequestHeaders]
            val allowHeaders = if (!requestedHeaders.isNullOrBlank()) {
                requestedHeaders
            } else {
                "Authorization, Content-Type, Cache-Control, Pragma, Range, If-Range, Access-Control-Request-Private-Network, X-Requested-With"
            }
            call.response.header(
                HttpHeaders.AccessControlAllowMethods,
                "GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS",
            )
            call.response.header(HttpHeaders.AccessControlAllowHeaders, allowHeaders)
            call.response.header(HttpHeaders.AccessControlMaxAge, "86400")
            call.response.header(
                HttpHeaders.Vary,
                "Origin, Access-Control-Request-Method, Access-Control-Request-Headers",
            )
            call.respond(HttpStatusCode.NoContent)
            finish()
            return@intercept
        }

        call.response.header(HttpHeaders.Vary, "Origin")

        if (call.request.local.uri != "/health") {
            BridgeLogger.http(
                "HTTP",
                "${call.request.local.method.value} ${call.request.local.uri}" +
                    if (!reqOrigin.isNullOrBlank()) " (Origin: $reqOrigin)" else "",
            )
        }
    }

    routing {
        suspend fun respondManifest(call: ApplicationCall) {
            val baseUrl = BridgeHttpServer.resolveLoopbackBaseUrl(
                call.request.headers[HttpHeaders.Host],
                port,
            )
            applyNoCacheHeaders(call)
            call.respondText(
                text = ShiruBridgeScript.buildIndexJson(port, baseUrl),
                contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
            )
        }

        get("/") {
            respondManifest(call)
        }

        get("/index.json") {
            respondManifest(call)
        }

        get("/shiru/index.json") {
            respondManifest(call)
        }

        get("/shiru/bridge.js") {
            val baseUrl = BridgeHttpServer.resolveLoopbackBaseUrl(
                call.request.headers[HttpHeaders.Host],
                port,
            )
            applyNoCacheHeaders(call)
            call.respondText(
                text = ShiruBridgeScript.buildBridgeJs(port, baseUrl),
                contentType = ContentType("application", "javascript").withCharset(Charsets.UTF_8),
            )
        }

        get("/health") {
            applyNoCacheHeaders(call)
            val activeCount = extensionManager.getEnabledSources().size
            call.respond(
                HealthResponse(
                    status = "ok",
                    port = port,
                    activeSources = activeCount,
                ),
            )
        }

        get("/sources") {
            applyNoCacheHeaders(call)
            val extensions = extensionManager.extensions.value
            val nsfwMap = extensions.associate { it.pkgName to it.isNsfw }
            val sources = extensionManager.getEnabledSources().map { src ->
                NormalizedSourceDto(
                    id = src.id.toString(),
                    name = src.name,
                    lang = src.lang,
                    supportsLatest = src.supportsLatest,
                    baseUrl = src.baseUrl,
                    pkgName = src.pkgName,
                    isNsfw = nsfwMap[src.pkgName] ?: false,
                )
            }
            call.respond(sources)
        }

        get("/search") {
            val query = call.request.queryParameters["query"]?.trim().orEmpty()
            val sourceId = call.request.queryParameters["sourceId"]?.toLongOrNull()
            if (query.isEmpty() && sourceId == null) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("Missing query parameter"))
                return@get
            }
            try {
                val results = extensionManager.search(query, sourceId)
                call.respond(results)
            } catch (e: Throwable) {
                BridgeLogger.error("HTTP", "/search error: ${e.message}")
                call.respond(
                    HttpStatusCode.InternalServerError,
                    ErrorResponse(e.message ?: "Search failed"),
                )
            }
        }

        get("/episodes") {
            val sourceId = call.request.queryParameters["sourceId"]?.toLongOrNull()
            val animeUrl = call.request.queryParameters["animeUrl"]
            if (sourceId == null || animeUrl.isNullOrBlank()) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ErrorResponse("Missing sourceId or animeUrl"),
                )
                return@get
            }
            try {
                val episodes = extensionManager.getEpisodes(sourceId, animeUrl)
                call.respond(episodes)
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.NotFound, ErrorResponse(e.message ?: "Not found"))
            } catch (e: Throwable) {
                BridgeLogger.error("HTTP", "/episodes error: ${e.message}")
                call.respond(
                    HttpStatusCode.InternalServerError,
                    ErrorResponse(e.message ?: "Failed to fetch episodes"),
                )
            }
        }

        get("/videos") {
            val sourceId = call.request.queryParameters["sourceId"]?.toLongOrNull()
            val episodeUrl = call.request.queryParameters["episodeUrl"]
            if (sourceId == null || episodeUrl.isNullOrBlank()) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ErrorResponse("Missing sourceId or episodeUrl"),
                )
                return@get
            }
            try {
                val baseUrl = BridgeHttpServer.resolveLoopbackBaseUrl(
                    call.request.headers[HttpHeaders.Host],
                    port,
                )
                val videos = extensionManager.getVideos(sourceId, episodeUrl, port, baseUrl)
                call.respond(videos)
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.NotFound, ErrorResponse(e.message ?: "Not found"))
            } catch (e: Throwable) {
                BridgeLogger.error("HTTP", "/videos error: ${e.message}")
                call.respond(
                    HttpStatusCode.InternalServerError,
                    ErrorResponse(e.message ?: "Failed to resolve videos"),
                )
            }
        }

        head("/proxy") {
            handleProxy(call, isHead = true, proxyClientProvider = proxyClientProvider)
        }

        get("/proxy") {
            handleProxy(call, isHead = false, proxyClientProvider = proxyClientProvider)
        }
    }
}

private fun applyNoCacheHeaders(call: ApplicationCall) {
    call.response.header(HttpHeaders.CacheControl, "no-store, no-cache, must-revalidate")
    call.response.header(HttpHeaders.Pragma, "no-cache")
}

private suspend fun handleProxy(
    call: ApplicationCall,
    isHead: Boolean,
    proxyClientProvider: () -> OkHttpClient,
) {
    val targetUrl = call.request.queryParameters["url"]?.trim()
    if (targetUrl.isNullOrBlank() ||
        (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://"))
    ) {
        call.respond(HttpStatusCode.BadRequest, ErrorResponse("Invalid or missing target url"))
        return
    }

    val headersJson = call.request.queryParameters["headers"]
    val extraHeaders: Map<String, String> = if (!headersJson.isNullOrBlank()) {
        try {
            BridgeHttpServer.proxyJsonParser.decodeFromString<Map<String, String>>(headersJson)
        } catch (_: Throwable) {
            emptyMap()
        }
    } else {
        emptyMap()
    }

    val reqBuilder = Request.Builder().url(targetUrl)
    if (isHead) reqBuilder.head() else reqBuilder.get()

    extraHeaders.forEach { (k, v) ->
        if (!k.equals("Host", ignoreCase = true) && !k.equals("Content-Length", ignoreCase = true)) {
            reqBuilder.header(k, v)
        }
    }

    val rangeHeader = call.request.headers[HttpHeaders.Range]
    if (!rangeHeader.isNullOrBlank()) {
        reqBuilder.header("Range", rangeHeader)
    }
    val ifRangeHeader = call.request.headers["If-Range"]
    if (!ifRangeHeader.isNullOrBlank()) {
        reqBuilder.header("If-Range", ifRangeHeader)
    }

    val client = proxyClientProvider()

    try {
        val upstream = withContext(Dispatchers.IO) {
            client.newCall(reqBuilder.build()).execute()
        }

        upstream.use { resp ->
            val status = HttpStatusCode.fromValue(resp.code)
            val acceptRanges = resp.header("Accept-Ranges") ?: "bytes"
            val contentRange = resp.header("Content-Range")
            val contentLength = resp.header("Content-Length")
            val upstreamType = resp.header("Content-Type")

            call.response.header(HttpHeaders.AcceptRanges, acceptRanges)
            if (contentRange != null) {
                call.response.header(HttpHeaders.ContentRange, contentRange)
            }
            if (contentLength != null) {
                call.response.header(HttpHeaders.ContentLength, contentLength)
            }

            val contentType = upstreamType?.let {
                try {
                    ContentType.parse(it)
                } catch (_: Throwable) {
                    ContentType.Application.OctetStream
                }
            } ?: ContentType.Application.OctetStream

            if (isHead) {
                call.respond(status, "")
                return
            }

            call.respondOutputStream(contentType = contentType, status = status) {
                withContext(Dispatchers.IO) {
                    resp.body.byteStream().use { input ->
                        input.copyTo(this@respondOutputStream, bufferSize = 64 * 1024)
                    }
                }
            }
        }
    } catch (e: Throwable) {
        BridgeLogger.warn("Proxy", "Proxy error for $targetUrl: ${e.message}")
        if (!call.response.isCommitted) {
            call.respond(
                HttpStatusCode.BadGateway,
                ErrorResponse("Upstream proxy error: ${e.message}"),
            )
        }
    }
}
