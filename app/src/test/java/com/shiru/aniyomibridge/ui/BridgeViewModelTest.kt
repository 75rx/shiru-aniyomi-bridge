package com.shiru.aniyomibridge.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.shiru.aniyomibridge.runtime.AniyomiExtensionManager
import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.BridgePreferences
import com.shiru.aniyomibridge.runtime.DiscoveredExtension
import com.shiru.aniyomibridge.runtime.LoadedAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BridgeViewModelTest {

    private lateinit var app: Application
    private lateinit var vm: BridgeViewModel
    private lateinit var extManager: AniyomiExtensionManager
    private lateinit var prefs: BridgePreferences

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = Injekt.get()
        prefs.setPort(BridgePreferences.DEFAULT_PORT)
        prefs.setAutoStartEnabled(true)
        extManager = Injekt.get()
        // Wait for BridgeApp initial background scan to settle before configuring test fixtures
        val scanDeadline = System.currentTimeMillis() + 5000
        while (extManager.isScanning.value && System.currentTimeMillis() < scanDeadline) {
            Thread.sleep(25)
        }
        BridgeLogger.clear()
        vm = BridgeViewModel(app)
    }

    private fun awaitCondition(timeoutMs: Long = 5000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `updatePort validates bounds updates configuredPort and emits statusMessage`() {
        vm.updatePort("80")
        assertEquals("Port must be between 1024 and 65535", vm.statusMessage.value)
        assertEquals(BridgePreferences.DEFAULT_PORT, vm.configuredPort.value)

        vm.consumeStatusMessage()
        assertNull(vm.statusMessage.value)

        vm.updatePort("abc")
        assertEquals("Port must be between 1024 and 65535", vm.statusMessage.value)

        vm.updatePort("9123")
        assertEquals(9123, vm.configuredPort.value)
        assertEquals("Bridge port set to 9123", vm.statusMessage.value)
    }

    @Test
    fun `customRepo management validates scheme fetches JSON and removes entries`() {
        vm.addCustomRepo("ftp://invalid.repo")
        assertEquals("Enter a valid http:// or https:// JSON URL", vm.statusMessage.value)
        assertTrue(vm.customRepos.value.isEmpty())

        val mockServer = MockWebServer()
        mockServer.start()
        try {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""[{"name":"DemoExt","pkg":"eu.example.demo","apk":"demo.apk","lang":"en","version":"1.0"}]"""),
            )
            val repoUrl = mockServer.url("/index.min.json").toString()
            vm.addCustomRepo(repoUrl)

            // Wait briefly for IO coroutine to populate repoEntries
            val deadline = System.currentTimeMillis() + 5000
            while (vm.repoEntries.value[repoUrl].isNullOrEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }

            val entries = vm.repoEntries.value[repoUrl]
            assertEquals(1, entries?.size)
            assertEquals("DemoExt", entries?.first()?.name)

            vm.removeCustomRepo(repoUrl)
            assertFalse(vm.customRepos.value.contains(repoUrl))
            assertFalse(vm.repoEntries.value.containsKey(repoUrl))
        } finally {
            mockServer.shutdown()
        }
    }

    @Test
    fun `diagnostic search episodes and videos pipeline populates diagnosticState`() {
        val testSource = object : AnimeHttpSource() {
            override val name = "DiagSource"
            override val baseUrl = "https://diag.example"
            override val lang = "en"
            override val supportsLatest = false
            override val client = OkHttpClient()

            override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
                return AnimesPage(
                    listOf(SAnime.create().apply { title = "Diag Anime"; url = "/anime/diag" }),
                    false,
                )
            }

            override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
                return listOf(SEpisode.create().apply { name = "Ep 1"; url = "/ep/1"; episode_number = 1f })
            }

            override suspend fun getVideoList(episode: SEpisode): List<Video> {
                return listOf(Video("https://cdn.example/1080.mp4", "1080p", "https://cdn.example/1080.mp4"))
            }

            override fun popularAnimeParse(response: Response) = throw UnsupportedOperationException()
            override fun searchAnimeParse(response: Response) = throw UnsupportedOperationException()
            override fun latestUpdatesParse(response: Response) = throw UnsupportedOperationException()
            override fun animeDetailsParse(response: Response) = throw UnsupportedOperationException()
            override fun episodeListParse(response: Response) = throw UnsupportedOperationException()
            override fun videoListParse(response: Response) = throw UnsupportedOperationException()
        }

        extManager.setExtensionsForTest(
            listOf(
                DiscoveredExtension(
                    pkgName = "eu.diag.ext",
                    name = "DiagSource",
                    versionName = "14.1",
                    versionCode = 1,
                    libVersion = 14.0,
                    lang = "en",
                    isNsfw = false,
                    icon = null,
                    isEnabled = true,
                    sources = listOf(
                        LoadedAnimeSource(
                            id = testSource.id,
                            name = testSource.name,
                            lang = testSource.lang,
                            supportsLatest = false,
                            baseUrl = testSource.baseUrl,
                            pkgName = "eu.diag.ext",
                            isConfigurable = false,
                            source = testSource,
                        ),
                    ),
                ),
            ),
        )

        vm.runTestSearch("diag", testSource.id)
        awaitCondition { !vm.diagnosticState.value.isSearching && vm.diagnosticState.value.animeResults.isNotEmpty() }
        assertEquals(1, vm.diagnosticState.value.animeResults.size)

        vm.loadTestEpisodes(vm.diagnosticState.value.animeResults.first())
        awaitCondition { !vm.diagnosticState.value.isLoadingEpisodes && vm.diagnosticState.value.episodes.isNotEmpty() }
        assertEquals(1, vm.diagnosticState.value.episodes.size)

        vm.loadTestVideos(vm.diagnosticState.value.episodes.first())
        awaitCondition { !vm.diagnosticState.value.isLoadingVideos && vm.diagnosticState.value.videos.isNotEmpty() }
        assertEquals(1, vm.diagnosticState.value.videos.size)
        assertEquals("1080p", vm.diagnosticState.value.videos.first().quality)

        vm.clearLogs()
        assertTrue(vm.logs.value.isEmpty())
    }
}
