package eu.kanade.tachiyomi

import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.utils.preferencesKey
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.normalizeMediaUrl
import eu.kanade.tachiyomi.network.normalizeUrl
import eu.kanade.tachiyomi.network.resolveUrl
import eu.kanade.tachiyomi.util.asJsoup
import eu.kanade.tachiyomi.util.attrOrText
import eu.kanade.tachiyomi.util.lang.awaitSingle
import eu.kanade.tachiyomi.util.selectInt
import eu.kanade.tachiyomi.util.selectText
import eu.kanade.tachiyomi.util.system.ChildFirstDexClassLoader
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rx.Observable

class TachiyomiRuntimeTest {

    @Test
    fun `Requests URL helpers normalize and resolve relative protocol and path URLs`() {
        assertEquals("https://cdn.example/video.mp4", "//cdn.example/video.mp4".normalizeUrl())
        assertEquals("https://example.com/path", "example.com/path".normalizeUrl())
        assertEquals("https://actual.example/a", "prefix https://actual.example/a".normalizeUrl())

        assertEquals("/anime/123", normalizeMediaUrl("https://site.example/anime/123", "https://site.example"))
        assertEquals("https://other.example/x", normalizeMediaUrl("https://other.example/x", "https://site.example"))
        assertEquals("https://cdn.example/img.jpg", normalizeMediaUrl("//cdn.example/img.jpg", "https://site.example"))

        assertEquals("https://site.example/anime/1", resolveUrl("https://site.example/", "/anime/1"))
        assertEquals("https://other.example/v", resolveUrl("https://site.example", "https://other.example/v"))

        val getReq = GET("https://site.example/api", Headers.headersOf("X-Test", "1"))
        assertEquals("GET", getReq.method)
        assertEquals("1", getReq.header("X-Test"))

        val postReq = POST("https://site.example/api")
        assertEquals("POST", postReq.method)
    }

    @Test
    fun `AnimeHttpSource deterministic id setUrlWithoutDomain and getVideoSize work accurately`() {
        val mockServer = MockWebServer()
        mockServer.start()
        try {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-1/1048576"),
            )

            val source = object : AnimeHttpSource() {
                override val name = "SampleSource"
                override val baseUrl = mockServer.url("/").toString().trimEnd('/')
                override val lang = "en"
                override val supportsLatest = false
                override val client = okhttp3.OkHttpClient()

                override fun popularAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()
                override fun searchAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()
                override fun latestUpdatesParse(response: Response): AnimesPage = throw UnsupportedOperationException()
                override fun animeDetailsParse(response: Response): SAnime = throw UnsupportedOperationException()
                override fun episodeListParse(response: Response): List<SEpisode> = throw UnsupportedOperationException()
                override fun videoListParse(response: Response): List<Video> = throw UnsupportedOperationException()
            }

            assertTrue(source.id > 0L)
            assertEquals(source.id, generateExpectedId("SampleSource", "en", 1))

            val anime = SAnime.create()
            with(source) {
                anime.setUrlWithoutDomain("https://another.com/anime/one piece?page=2")
            }
            assertEquals("/anime/one piece?page=2", anime.url)

            val video = Video(
                videoUrl = mockServer.url("/video.mp4").toString(),
                videoTitle = "1080p",
            )
            val size = source.getVideoSize(video, 1)
            assertEquals(1048576L, size)
        } finally {
            mockServer.shutdown()
        }
    }

    @Test
    fun `Video HttpServer helpers Tracks SAnime and SEpisode copy semantics preserve state`() {
        val video = Video(
            url = "https://site.example/ep/1",
            quality = "1080p",
            videoUrl = "http://localhost:1/stream.m3u8",
            subtitleTracks = listOf(Track("https://site.example/sub.vtt", "English")),
        )
        assertTrue(video.usesHttpServer())
        val updated = video.copyHttpServer(45678)
        assertEquals("http://localhost:45678/stream.m3u8", updated.videoUrl)

        val animeCopy = SAnime.create().apply {
            url = "/a/1"
            title = "Title"
            status = SAnime.COMPLETED
        }.copy()
        assertEquals("Title", animeCopy.title)
        assertEquals(SAnime.COMPLETED, animeCopy.status)

        assertEquals("source_42", preferencesKey(42L))
    }

    @Test
    fun `JsoupExtensions RxCoroutineBridge and ChildFirstDexClassLoader delegation work as expected`() = runTest {
        val html = "<div class='card'><span class='title'>Frieren</span><span class='ep'>28</span><a href='/watch'>Play</a></div>"
        val doc = Jsoup.parse(html)
        val card = doc.selectFirst(".card")!!
        assertEquals("Frieren", card.selectText(".title"))
        assertEquals(28, card.selectInt(".ep"))
        assertEquals("/watch", card.selectFirst("a")!!.attrOrText("href"))
        assertEquals("Play", card.selectFirst("a")!!.attrOrText("text"))

        val fakeResponse = Response.Builder()
            .request(Request.Builder().url("https://example.com").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(html.toResponseBody("text/html".toMediaType()))
            .build()
        assertEquals("Frieren", fakeResponse.asJsoup().selectText(".title"))

        val singleVal = Observable.just("hello-rx").awaitSingle()
        assertEquals("hello-rx", singleVal)

        val loader = ChildFirstDexClassLoader("", null, null, javaClass.classLoader!!)
        assertTrue(loader.shouldDelegateToParent("eu.kanade.tachiyomi.animesource.AnimeSource"))
        assertTrue(loader.shouldDelegateToParent("okhttp3.OkHttpClient"))
        assertTrue(loader.shouldDelegateToParent("androidx.preference.Preference"))
        assertFalse(loader.shouldDelegateToParent("eu.kanade.tachiyomi.animeextension.en.custom.CustomSource"))
    }

    private fun generateExpectedId(name: String, lang: String, versionId: Int): Long {
        val key = "${name.lowercase()}/$lang/$versionId"
        val bytes = java.security.MessageDigest.getInstance("MD5").digest(key.toByteArray())
        return (0..7).map { bytes[it].toLong() and 0xff shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
    }
}
