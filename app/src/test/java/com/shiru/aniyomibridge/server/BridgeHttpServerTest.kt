package com.shiru.aniyomibridge.server

import com.shiru.aniyomibridge.runtime.DiscoveredExtension
import com.shiru.aniyomibridge.runtime.ExtensionBridge
import com.shiru.aniyomibridge.runtime.LoadedAnimeSource
import com.shiru.aniyomibridge.runtime.NormalizedAnimeDto
import com.shiru.aniyomibridge.runtime.NormalizedEpisodeDto
import com.shiru.aniyomibridge.runtime.NormalizedVideoDto
import eu.kanade.tachiyomi.animesource.AnimeSource
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder

class BridgeHttpServerTest {

    private fun createMockBridge(): Pair<ExtensionBridge, MutableStateFlow<List<DiscoveredExtension>>> {
        val dummySource = mockk<AnimeSource>(relaxed = true) {
            every { id } returns 123456L
            every { name } returns "TestAnime"
            every { lang } returns "en"
        }
        val loaded = LoadedAnimeSource(
            id = 123456L,
            name = "TestAnime",
            lang = "en",
            supportsLatest = true,
            baseUrl = "https://anime.example.com",
            pkgName = "eu.kanade.tachiyomi.animeextension.en.testanime",
            isConfigurable = false,
            source = dummySource,
        )
        val extFlow = MutableStateFlow(
            listOf(
                DiscoveredExtension(
                    pkgName = loaded.pkgName,
                    name = "TestAnime",
                    versionName = "14.1",
                    versionCode = 1,
                    libVersion = 14.0,
                    lang = "en",
                    isNsfw = true,
                    icon = null,
                    isEnabled = true,
                    sources = listOf(loaded),
                ),
            ),
        )
        val bridge = mockk<ExtensionBridge>()
        every { bridge.extensions } returns extFlow
        every { bridge.getEnabledSources() } answers {
            extFlow.value.filter { it.isEnabled && it.errorMessage == null }.flatMap { it.sources }
        }
        return bridge to extFlow
    }

    @Test
    fun `OPTIONS preflight with Shiru cache reload headers returns 204 with full CORS and PNA headers`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        val response = client.options("/shiru/index.json") {
            header(HttpHeaders.Origin, "http://localhost")
            header(HttpHeaders.AccessControlRequestMethod, "GET")
            header(HttpHeaders.AccessControlRequestHeaders, "cache-control,pragma")
            header("Access-Control-Request-Private-Network", "true")
        }

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertEquals("*", response.headers[HttpHeaders.AccessControlAllowOrigin])
        assertEquals("true", response.headers["Access-Control-Allow-Private-Network"])
        val allowHeaders = response.headers[HttpHeaders.AccessControlAllowHeaders].orEmpty().lowercase()
        assertTrue("Expected cache-control in $allowHeaders", allowHeaders.contains("cache-control"))
        assertTrue("Expected pragma in $allowHeaders", allowHeaders.contains("pragma"))
        val allowMethods = response.headers[HttpHeaders.AccessControlAllowMethods].orEmpty()
        assertTrue(allowMethods.contains("GET"))
        assertTrue(allowMethods.contains("OPTIONS"))
    }

    @Test
    fun `OPTIONS preflight from null origin and https origin succeeds for web workers`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        for (origin in listOf("null", "https://localhost", "capacitor://localhost")) {
            val res = client.options("/health") {
                header(HttpHeaders.Origin, origin)
                header(HttpHeaders.AccessControlRequestMethod, "GET")
            }
            assertEquals("Origin=$origin failed", HttpStatusCode.NoContent, res.status)
            assertEquals("*", res.headers[HttpHeaders.AccessControlAllowOrigin])
            assertEquals("true", res.headers["Access-Control-Allow-Private-Network"])
        }
    }

    @Test
    fun `manifest endpoints return valid Shiru config with dynamic loopback host and no-cache headers`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        for (path in listOf("/shiru/index.json", "/index.json", "/")) {
            val res = client.get(path) {
                header(HttpHeaders.Host, "127.0.0.1:8765")
                header(HttpHeaders.Origin, "http://localhost")
            }
            assertEquals(HttpStatusCode.OK, res.status)
            assertEquals("*", res.headers[HttpHeaders.AccessControlAllowOrigin])
            assertEquals("true", res.headers["Access-Control-Allow-Private-Network"])
            assertTrue(res.headers[HttpHeaders.CacheControl].orEmpty().contains("no-store"))

            val jsonArray = Json.parseToJsonElement(res.bodyAsText()).jsonArray
            assertEquals(1, jsonArray.size)
            val entry = jsonArray[0].jsonObject
            assertEquals("aniyomi-bridge", entry["id"]?.jsonPrimitive?.content)
            assertEquals("http://127.0.0.1:8765/shiru/bridge.js", entry["main"]?.jsonPrimitive?.content)
            assertEquals("http://127.0.0.1:8765/shiru/index.json", entry["update"]?.jsonPrimitive?.content)
        }

        val localhostRes = client.get("/shiru/index.json") {
            header(HttpHeaders.Host, "localhost:8765")
        }
        val localhostEntry = Json.parseToJsonElement(localhostRes.bodyAsText()).jsonArray[0].jsonObject
        assertEquals("http://localhost:8765/shiru/bridge.js", localhostEntry["main"]?.jsonPrimitive?.content)

        // Untrusted Host header must not poison manifest URLs
        val spoofRes = client.get("/shiru/index.json") {
            header(HttpHeaders.Host, "attacker.example:9999")
        }
        val spoofEntry = Json.parseToJsonElement(spoofRes.bodyAsText()).jsonArray[0].jsonObject
        assertEquals("http://localhost:8765/shiru/bridge.js", spoofEntry["main"]?.jsonPrimitive?.content)
    }

    @Test
    fun `bridge js injects request loopback base url with no unreplaced template tokens`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 9123) { OkHttpClient() }
        }

        val res = client.get("/shiru/bridge.js") {
            header(HttpHeaders.Host, "localhost:9123")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        val body = res.bodyAsText()
        assertTrue(body.contains("const BASE_URL = 'http://localhost:9123';"))
        assertFalse(body.contains("__BRIDGE_BASE_URL__"))
        assertFalse(body.contains("__BRIDGE_PORT__"))
        assertTrue(res.headers[HttpHeaders.ContentType].orEmpty().contains("javascript"))
    }

    @Test
    fun `health and sources endpoints return expected bridge state`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        val healthRes = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthRes.status)
        val healthJson = Json.parseToJsonElement(healthRes.bodyAsText()).jsonObject
        assertEquals("ok", healthJson["status"]?.jsonPrimitive?.content)
        assertEquals("8765", healthJson["port"]?.jsonPrimitive?.content)
        assertEquals("1", healthJson["activeSources"]?.jsonPrimitive?.content)

        val sourcesRes = client.get("/sources")
        assertEquals(HttpStatusCode.OK, sourcesRes.status)
        val sourcesArr = Json.parseToJsonElement(sourcesRes.bodyAsText()).jsonArray
        assertEquals(1, sourcesArr.size)
        val src = sourcesArr[0].jsonObject
        assertEquals("123456", src["id"]?.jsonPrimitive?.content)
        assertEquals("TestAnime", src["name"]?.jsonPrimitive?.content)
        assertEquals("true", src["isNsfw"]?.jsonPrimitive?.content)
    }

    @Test
    fun `search episodes and videos validate params handle errors and pass dynamic baseUrl`() = testApplication {
        val (bridge, _) = createMockBridge()
        coEvery { bridge.search("frieren", null) } returns listOf(
            NormalizedAnimeDto(
                sourceId = "123456",
                sourceName = "TestAnime",
                lang = "en",
                title = "Sousou no Frieren",
                url = "/anime/frieren",
            ),
        )
        coEvery { bridge.getEpisodes(123456L, "/anime/frieren") } returns listOf(
            NormalizedEpisodeDto(
                sourceId = "123456",
                name = "Episode 1",
                url = "/ep/1",
                episodeNumber = 1f,
                dateUpload = 1000L,
            ),
        )
        coEvery { bridge.getEpisodes(999L, "/missing") } throws IllegalArgumentException("Source 999 not found")
        coEvery {
            bridge.getVideos(123456L, "/ep/1", 8765, "http://127.0.0.1:8765")
        } returns listOf(
            NormalizedVideoDto(
                sourceId = "123456",
                quality = "1080p",
                videoTitle = "1080p",
                videoUrl = "https://cdn.example/video.mp4",
                proxyUrl = "http://127.0.0.1:8765/proxy?url=https%3A%2F%2Fcdn.example%2Fvideo.mp4",
                resolution = 1080,
            ),
        )

        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        assertEquals(HttpStatusCode.BadRequest, client.get("/search").status)
        val searchOk = client.get("/search?query=frieren")
        assertEquals(HttpStatusCode.OK, searchOk.status)
        assertTrue(searchOk.bodyAsText().contains("Sousou no Frieren"))

        assertEquals(HttpStatusCode.BadRequest, client.get("/episodes?sourceId=123456").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/episodes?sourceId=999&animeUrl=/missing").status)
        val epOk = client.get("/episodes?sourceId=123456&animeUrl=/anime/frieren")
        assertEquals(HttpStatusCode.OK, epOk.status)
        assertTrue(epOk.bodyAsText().contains("Episode 1"))

        assertEquals(HttpStatusCode.BadRequest, client.get("/videos").status)
        val vidOk = client.get("/videos?sourceId=123456&episodeUrl=/ep/1") {
            header(HttpHeaders.Host, "127.0.0.1:8765")
        }
        assertEquals(HttpStatusCode.OK, vidOk.status)
        assertTrue(vidOk.bodyAsText().contains("http://127.0.0.1:8765/proxy"))
        coVerify { bridge.getVideos(123456L, "/ep/1", 8765, "http://127.0.0.1:8765") }
    }

    @Test
    fun `proxy supports header injection byte range requests HEAD and rejects invalid urls`() = testApplication {
        val mockUpstream = MockWebServer()
        mockUpstream.start()
        try {
            val fullPayload = "0123456789ABCDEF"
            mockUpstream.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Accept-Ranges", "bytes")
                    .setHeader("Content-Range", "bytes 0-5/${fullPayload.length}")
                    .setBody(fullPayload.substring(0, 6)),
            )
            mockUpstream.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Accept-Ranges", "bytes")
                    .setHeader("Content-Length", fullPayload.length.toString()),
            )

            val (bridge, _) = createMockBridge()
            application {
                configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
            }

            // Invalid scheme rejection
            assertEquals(HttpStatusCode.BadRequest, client.get("/proxy?url=file:///etc/passwd").status)
            assertEquals(HttpStatusCode.BadRequest, client.get("/proxy").status)

            val targetUrl = mockUpstream.url("/stream.mp4").toString()
            val encodedTarget = URLEncoder.encode(targetUrl, "UTF-8")
            val encodedHeaders = URLEncoder.encode(
                """{"Referer":"https://embed.example/","User-Agent":"BridgeUA","Host":"evil.local"}""",
                "UTF-8",
            )

            val rangeRes = client.get("/proxy?url=$encodedTarget&headers=$encodedHeaders") {
                header(HttpHeaders.Range, "bytes=0-5")
                header("If-Range", "\"etag-1\"")
            }
            assertEquals(HttpStatusCode.PartialContent, rangeRes.status)
            assertEquals("bytes 0-5/16", rangeRes.headers[HttpHeaders.ContentRange])
            assertEquals("bytes", rangeRes.headers[HttpHeaders.AcceptRanges])
            assertEquals("012345", rangeRes.bodyAsText())

            val upstreamReq1 = mockUpstream.takeRequest()
            assertEquals("GET", upstreamReq1.method)
            assertEquals("https://embed.example/", upstreamReq1.getHeader("Referer"))
            assertEquals("BridgeUA", upstreamReq1.getHeader("User-Agent"))
            assertEquals("bytes=0-5", upstreamReq1.getHeader("Range"))
            assertEquals("\"etag-1\"", upstreamReq1.getHeader("If-Range"))
            assertFalse("Host override should be stripped", upstreamReq1.getHeader("Host") == "evil.local")

            val headRes = client.head("/proxy?url=$encodedTarget")
            assertEquals(HttpStatusCode.OK, headRes.status)
            assertEquals("bytes", headRes.headers[HttpHeaders.AcceptRanges])
            assertEquals("16", headRes.headers[HttpHeaders.ContentLength])
            val upstreamReq2 = mockUpstream.takeRequest()
            assertEquals("HEAD", upstreamReq2.method)
        } finally {
            mockUpstream.shutdown()
        }
    }

    @Test
    fun `proxy returns 502 BadGateway when upstream cannot be reached`() = testApplication {
        val (bridge, _) = createMockBridge()
        application {
            configureBridgeRoutes(bridge, 8765) { OkHttpClient() }
        }

        val unusedPort = ServerSocket(0).use { it.localPort }
        val res = client.get("/proxy?url=${URLEncoder.encode("http://127.0.0.1:$unusedPort/dead.mp4", "UTF-8")}")
        assertEquals(HttpStatusCode.BadGateway, res.status)
        assertTrue(res.bodyAsText().contains("Upstream proxy error"))
    }

    @Test
    fun `real CIO server starts serves real TCP HTTP and OPTIONS requests and stops cleanly`() {
        val port = ServerSocket(0).use { it.localPort }
        val (bridge, _) = createMockBridge()
        val server = BridgeHttpServer(bridge) { OkHttpClient() }

        server.start(port)
        try {
            val httpClient = OkHttpClient()

            val optionsReq = Request.Builder()
                .url("http://127.0.0.1:$port/shiru/index.json")
                .method("OPTIONS", null)
                .header("Origin", "http://localhost")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "cache-control,pragma")
                .build()
            httpClient.newCall(optionsReq).execute().use { resp ->
                assertEquals(204, resp.code)
                assertEquals("*", resp.header("Access-Control-Allow-Origin"))
                assertEquals("true", resp.header("Access-Control-Allow-Private-Network"))
            }

            val manifestReq = Request.Builder()
                .url("http://127.0.0.1:$port/shiru/index.json")
                .get()
                .build()
            httpClient.newCall(manifestReq).execute().use { resp ->
                assertEquals(200, resp.code)
                val body = resp.body.string()
                assertTrue(body.contains("\"id\": \"aniyomi-bridge\""))
                assertTrue(body.contains("http://127.0.0.1:$port/shiru/bridge.js"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `startWithFallback automatically picks next free loopback port when preferred port is occupied`() {
        val blocker = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val occupiedPort = blocker.localPort
        val (bridge, _) = createMockBridge()
        val server = BridgeHttpServer(bridge) { OkHttpClient() }

        try {
            val actualPort = server.startWithFallback(occupiedPort)
            assertTrue("Expected fallback port != $occupiedPort", actualPort != occupiedPort)

            val httpClient = OkHttpClient()
            val req = Request.Builder()
                .url("http://127.0.0.1:$actualPort/health")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.body.string().contains("\"port\":$actualPort"))
            }
        } finally {
            server.stop()
            blocker.close()
        }
    }
}
