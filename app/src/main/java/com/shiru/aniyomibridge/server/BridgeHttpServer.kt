package com.shiru.aniyomibridge.server

import com.shiru.aniyomibridge.runtime.AniyomiExtensionManager
import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.NormalizedSourceDto
import eu.kanade.tachiyomi.network.NetworkHelper
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Serializable
data class HealthResponse(
    val status: String,
    val port: Int,
    val activeSources: Int,
    val version: String = "1.0.0",
)

@Serializable
data class ErrorResponse(
    val error: String,
)

class BridgeHttpServer(
    private val extensionManager: AniyomiExtensionManager,
) {
    private var server: EmbeddedServer<*, *>? = null
    private val jsonParser = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun start(port: Int) {
        stop()
        val instance = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            install(ContentNegotiation) {
                json(jsonParser)
            }
            install(CORS) {
                anyHost()
                allowMethod(HttpMethod.Options)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Post)
                allowMethod(HttpMethod.Head)
                allowHeader(HttpHeaders.ContentType)
                allowHeader(HttpHeaders.Authorization)
                allowHeader(HttpHeaders.Range)
                allowHeader("If-Range")
                allowHeader("Access-Control-Request-Private-Network")
                allowNonSimpleContentTypes = true
                exposeHeader(HttpHeaders.ContentRange)
                exposeHeader(HttpHeaders.ContentLength)
                exposeHeader(HttpHeaders.AcceptRanges)
                exposeHeader(HttpHeaders.ContentType)
            }

            intercept(ApplicationCallPipeline.Plugins) {
                call.response.header("Access-Control-Allow-Private-Network", "true")
                if (call.request.local.uri != "/health") {
                    BridgeLogger.http(
                        "HTTP",
                        "${call.request.local.method.value} ${call.request.local.uri}",
                    )
                }
            }

            routing {
                options("/{...}") {
                    call.response.header("Access-Control-Allow-Origin", "*")
                    call.response.header("Access-Control-Allow-Methods", "GET, POST, HEAD, OPTIONS")
                    call.response.header("Access-Control-Allow-Headers", "*")
                    call.response.header("Access-Control-Allow-Private-Network", "true")
                    call.respond(HttpStatusCode.OK, "")
                }

                get("/health") {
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
                        val videos = extensionManager.getVideos(sourceId, episodeUrl, port)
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

                get("/shiru/index.json") {
                    call.respondText(
                        text = ShiruBridgeScript.buildIndexJson(port),
                        contentType = ContentType.Application.Json,
                    )
                }

                get("/shiru/bridge.js") {
                    call.respondText(
                        text = ShiruBridgeScript.buildBridgeJs(port),
                        contentType = ContentType("application", "javascript"),
                    )
                }

                head("/proxy") {
                    handleProxy(call, isHead = true)
                }

                get("/proxy") {
                    handleProxy(call, isHead = false)
                }
            }
        }
        instance.start(wait = false)
        server = instance
        BridgeLogger.info("Server", "Ktor CIO server listening on http://127.0.0.1:$port")
    }

    private suspend fun handleProxy(
        call: io.ktor.server.application.ApplicationCall,
        isHead: Boolean,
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
                jsonParser.decodeFromString<Map<String, String>>(headersJson)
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

        val client = Injekt.get<NetworkHelper>().nonCloudflareClient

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

    fun stop() {
        val current = server ?: return
        server = null
        try {
            current.stop(250, 1000)
            BridgeLogger.info("Server", "Ktor CIO server stopped")
        } catch (_: Throwable) {
        }
    }
}
