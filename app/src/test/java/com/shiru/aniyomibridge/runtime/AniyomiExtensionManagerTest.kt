package com.shiru.aniyomibridge.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AniyomiExtensionManagerTest {

    private lateinit var context: Context
    private lateinit var prefs: BridgePreferences
    private lateinit var manager: AniyomiExtensionManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = BridgePreferences(context)
        manager = AniyomiExtensionManager(context, prefs)
    }

    @Test
    fun `scanExtensions detects feature and metadata filters non-extensions and flags incompatible libVersion`() = runTest {
        val shadowPm = Shadows.shadowOf(context.packageManager)

        val unrelatedPkg = PackageInfo().apply {
            packageName = "com.unrelated.app"
            versionName = "1.0"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.unrelated.app"
                name = "Unrelated"
            }
        }
        val mangaPkg = PackageInfo().apply {
            packageName = "eu.kanade.tachiyomi.extension.en.mangadex"
            versionName = "1.4.2"
            reqFeatures = arrayOf(FeatureInfo().apply { name = "tachiyomi.extension" })
            applicationInfo = ApplicationInfo().apply {
                packageName = "eu.kanade.tachiyomi.extension.en.mangadex"
                metaData = Bundle().apply {
                    putString("tachiyomi.extension.class", ".MangaDex")
                }
            }
        }
        val badLibPkg = PackageInfo().apply {
            packageName = "eu.kanade.tachiyomi.animeextension.en.old"
            versionName = "10.2"
            reqFeatures = arrayOf(FeatureInfo().apply { name = "tachiyomi.animeextension" })
            applicationInfo = ApplicationInfo().apply {
                packageName = "eu.kanade.tachiyomi.animeextension.en.old"
                metaData = Bundle().apply {
                    putString("aniyomix.name", "Aniyomi: OldExt")
                    putInt("tachiyomi.animeextension.nsfw", 1)
                }
            }
        }
        val missingClassMetaPkg = PackageInfo().apply {
            packageName = "eu.kanade.tachiyomi.animeextension.en.nometa"
            versionName = "14.5"
            reqFeatures = arrayOf(FeatureInfo().apply { name = "aniyomi.extension" })
            applicationInfo = ApplicationInfo().apply {
                packageName = "eu.kanade.tachiyomi.animeextension.en.nometa"
                metaData = Bundle().apply {
                    putString("aniyomix.name", "AniZen: NoMetaExt")
                }
            }
        }

        shadowPm.installPackage(unrelatedPkg)
        shadowPm.installPackage(mangaPkg)
        shadowPm.installPackage(badLibPkg)
        shadowPm.installPackage(missingClassMetaPkg)

        val results = manager.scanExtensions()
        assertFalse(results.any { it.pkgName == "com.unrelated.app" })
        assertFalse("Manga extensions must be excluded in anime-only bridge", results.any { it.pkgName == "eu.kanade.tachiyomi.extension.en.mangadex" })

        val oldExt = results.firstOrNull { it.pkgName == "eu.kanade.tachiyomi.animeextension.en.old" }
        assertNotNull(oldExt)
        assertEquals("OldExt", oldExt!!.name)
        assertTrue(oldExt.isNsfw)
        assertTrue(oldExt.errorMessage.orEmpty().contains("Incompatible libVersion"))

        val noMetaExt = results.firstOrNull { it.pkgName == "eu.kanade.tachiyomi.animeextension.en.nometa" }
        assertNotNull(noMetaExt)
        assertEquals("NoMetaExt", noMetaExt!!.name)
        assertTrue(noMetaExt.errorMessage.orEmpty().contains("Missing tachiyomi.animeextension.class"))
    }

    @Test
    fun `search getEpisodes and getVideos normalize results handle hosters resolve videos and isolate source failures`() = runTest {
        val workingSource = object : AnimeHttpSource(), ConfigurableAnimeSource {
            override val name = "WorkingSource"
            override val baseUrl = "https://working.example.com"
            override val lang = "en"
            override val supportsLatest = true

            override suspend fun getPopularAnime(page: Int): AnimesPage {
                return AnimesPage(
                    listOf(
                        SAnime.create().apply {
                            title = "Popular Show"
                            url = "https://working.example.com/anime/popular"
                        },
                    ),
                    hasNextPage = false,
                )
            }

            override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
                return AnimesPage(
                    listOf(
                        SAnime.create().apply {
                            title = "Result for $query"
                            url = "https://working.example.com/anime/searched"
                        },
                    ),
                    hasNextPage = false,
                )
            }

            override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
                return listOf(
                    SEpisode.create().apply {
                        name = "Episode 1"
                        url = "https://working.example.com/ep/1"
                        episode_number = 1f
                        date_upload = 42L
                    },
                )
            }

            override suspend fun getHosterList(episode: SEpisode): List<Hoster> {
                return listOf(
                    Hoster(
                        hosterUrl = "https://embed.example/v/1",
                        hosterName = "StreamWish",
                        videoList = listOf(
                            Video(
                                videoUrl = "https://cdn.example/uninitialized.m3u8",
                                videoTitle = "1080p",
                                initialized = false,
                                resolution = 1080,
                                headers = okhttp3.Headers.headersOf("Referer", "https://embed.example/"),
                                subtitleTracks = listOf(Track("https://cdn.example/en.vtt", "English")),
                            ),
                        ),
                    ),
                )
            }

            override suspend fun resolveVideo(video: Video): Video {
                return video.copy(
                    videoUrl = "https://cdn.example/resolved-1080p.m3u8",
                    initialized = true,
                )
            }

            override fun setupPreferenceScreen(screen: PreferenceScreen) {
                val ctx = screen.context
                screen.addPreference(
                    SwitchPreferenceCompat(ctx).apply {
                        key = "pref_bool"
                        title = "Enable Dub"
                        setDefaultValue(true)
                        isChecked = true
                    },
                )
                screen.addPreference(
                    EditTextPreference(ctx).apply {
                        key = "pref_text"
                        title = "Custom Domain"
                        summary = "Current: %s"
                        text = "working.example.com"
                    },
                )
                screen.addPreference(
                    ListPreference(ctx).apply {
                        key = "pref_list"
                        title = "Quality"
                        summary = "Selected: %s"
                        entries = arrayOf("1080p", "720p")
                        entryValues = arrayOf("1080", "720")
                        value = "1080"
                    },
                )
                screen.addPreference(
                    MultiSelectListPreference(ctx).apply {
                        key = "pref_multi"
                        title = "Mirrors"
                        entries = arrayOf("Mirror A", "Mirror B")
                        entryValues = arrayOf("a", "b")
                        values = setOf("a")
                    },
                )
            }

            override fun popularAnimeParse(response: Response) = throw UnsupportedOperationException()
            override fun searchAnimeParse(response: Response) = throw UnsupportedOperationException()
            override fun latestUpdatesParse(response: Response) = throw UnsupportedOperationException()
            override fun animeDetailsParse(response: Response) = throw UnsupportedOperationException()
            override fun episodeListParse(response: Response) = throw UnsupportedOperationException()
            override fun videoListParse(response: Response) = throw UnsupportedOperationException()
        }

        val failingSource = mockk<AnimeCatalogueSource>(relaxed = true) {
            every { id } returns 9999L
            every { name } returns "BrokenSource"
            every { lang } returns "en"
            every { getFilterList() } returns AnimeFilterList()
        }
        io.mockk.coEvery { failingSource.getSearchAnime(any(), any(), any()) } throws RuntimeException("boom")

        val pkg1 = "eu.kanade.tachiyomi.animeextension.en.working"
        val pkg2 = "eu.kanade.tachiyomi.animeextension.en.broken"
        manager.setExtensionsForTest(
            listOf(
                DiscoveredExtension(
                    pkgName = pkg1,
                    name = "WorkingSource",
                    versionName = "14.1",
                    versionCode = 1,
                    libVersion = 14.0,
                    lang = "en",
                    isNsfw = false,
                    icon = null,
                    isEnabled = true,
                    sources = listOf(
                        LoadedAnimeSource(
                            id = workingSource.id,
                            name = workingSource.name,
                            lang = workingSource.lang,
                            supportsLatest = true,
                            baseUrl = workingSource.baseUrl,
                            pkgName = pkg1,
                            isConfigurable = true,
                            source = workingSource,
                        ),
                    ),
                ),
                DiscoveredExtension(
                    pkgName = pkg2,
                    name = "BrokenSource",
                    versionName = "14.1",
                    versionCode = 1,
                    libVersion = 14.0,
                    lang = "en",
                    isNsfw = false,
                    icon = null,
                    isEnabled = true,
                    sources = listOf(
                        LoadedAnimeSource(
                            id = 9999L,
                            name = "BrokenSource",
                            lang = "en",
                            supportsLatest = false,
                            baseUrl = "https://broken.example",
                            pkgName = pkg2,
                            isConfigurable = false,
                            source = failingSource,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(2, manager.getEnabledSources().size)

        // Search succeeds even when failingSource throws
        val searchResults = manager.search("bocchi")
        assertEquals(1, searchResults.size)
        assertEquals("Result for bocchi", searchResults[0].title)
        assertEquals("/anime/searched", searchResults[0].url)

        // Blank search hits getPopularAnime
        val popularResults = manager.search("", workingSource.id)
        assertEquals(1, popularResults.size)
        assertEquals("/anime/popular", popularResults[0].url)

        // Episodes
        val episodes = manager.getEpisodes(workingSource.id, "/anime/searched")
        assertEquals(1, episodes.size)
        assertEquals("/ep/1", episodes[0].url)
        assertEquals(1f, episodes[0].episodeNumber)

        // Videos: hoster extraction + resolveVideo + header merge + custom baseUrl
        val videos = manager.getVideos(workingSource.id, "/ep/1", 8765, "http://localhost:8765")
        assertEquals(1, videos.size)
        val vid = videos[0]
        assertEquals("https://cdn.example/resolved-1080p.m3u8", vid.videoUrl)
        assertTrue(vid.proxyUrl.startsWith("http://localhost:8765/proxy?"))
        assertTrue(vid.quality.contains("StreamWish"))
        assertEquals("https://embed.example/", vid.headers["Referer"])
        assertTrue(vid.headers.containsKey("User-Agent"))
        assertEquals(1, vid.subtitleTracks.size)

        // Preferences extraction + saving
        val prefItems = manager.extractSourcePreferences(workingSource.id)
        assertEquals(4, prefItems.size)
        manager.updateSourcePreferenceBoolean(workingSource.id, "pref_bool", false)
        manager.updateSourcePreferenceString(workingSource.id, "pref_text", "mirror.example.com")
        manager.updateSourcePreferenceStringSet(workingSource.id, "pref_multi", setOf("a", "b"))

        val reloadedPrefs = manager.extractSourcePreferences(workingSource.id)
        assertFalse((reloadedPrefs[0] as SourcePreferenceItem.SwitchPref).value)
        assertEquals("mirror.example.com", (reloadedPrefs[1] as SourcePreferenceItem.TextPref).value)
        assertEquals(setOf("a", "b"), (reloadedPrefs[3] as SourcePreferenceItem.MultiSelectPref).values)

        // Toggle disabled hides source from getEnabledSources()
        manager.setExtensionEnabled(pkg1, false)
        assertEquals(1, manager.getEnabledSources().size)
        assertNull(manager.findSource(9999999L))
    }

    @Test
    fun `ExtensionPackageReceiver triggers rescan on package change intents`() {
        val receiver = ExtensionPackageReceiver()
        val intent = Intent(Intent.ACTION_PACKAGE_ADDED).apply {
            data = Uri.parse("package:eu.kanade.tachiyomi.animeextension.en.sample")
        }
        // Should execute cleanly without throwing even if Injekt holds BridgeApp's manager
        receiver.onReceive(context, intent)
    }
}
