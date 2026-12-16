package com.shiru.aniyomibridge.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import androidx.annotation.VisibleForTesting
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.TwoStatePreference
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.HttpServer
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.normalizeMediaUrl
import eu.kanade.tachiyomi.util.system.ChildFirstDexClassLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

interface ExtensionBridge {
    val extensions: StateFlow<List<DiscoveredExtension>>
    fun getEnabledSources(): List<LoadedAnimeSource>
    suspend fun search(query: String, sourceId: Long? = null): List<NormalizedAnimeDto>
    suspend fun getEpisodes(sourceId: Long, animeUrl: String): List<NormalizedEpisodeDto>
    suspend fun getVideos(
        sourceId: Long,
        episodeUrl: String,
        serverPort: Int,
        baseUrl: String = "http://localhost:$serverPort",
    ): List<NormalizedVideoDto>
}

class AniyomiExtensionManager(
    private val context: Context,
    private val prefs: BridgePreferences,
) : ExtensionBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeHttpServers = ConcurrentHashMap<Long, HttpServer>()

    private val _extensions = MutableStateFlow<List<DiscoveredExtension>>(emptyList())
    override val extensions: StateFlow<List<DiscoveredExtension>> = _extensions.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    @Suppress("DEPRECATION")
    private val packageFlags: Int = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    fun scanExtensionsAsync() {
        scope.launch {
            scanExtensions()
        }
    }

    suspend fun scanExtensions(): List<DiscoveredExtension> = withContext(Dispatchers.IO) {
        _isScanning.value = true
        try {
            val pm = context.packageManager
            val installedPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(packageFlags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(packageFlags)
            }

            val discovered = installedPkgs
                .asSequence()
                .filter { isAniyomiExtensionPackage(it) }
                .map { loadExtension(pm, it) }
                .sortedBy { it.name.lowercase() }
                .toList()

            _extensions.value = discovered
            val enabledSourceCount = discovered.filter { it.isEnabled }.sumOf { it.sources.size }
            BridgeLogger.info(
                TAG,
                "Scanned ${discovered.size} extension APK(s), $enabledSourceCount active source(s).",
            )
            discovered
        } catch (e: Throwable) {
            BridgeLogger.error(TAG, "Extension scan failed: ${e.message}")
            _extensions.value
        } finally {
            _isScanning.value = false
        }
    }

    @VisibleForTesting
    internal fun setExtensionsForTest(list: List<DiscoveredExtension>) {
        _extensions.value = list
    }

    fun onPackageChanged(pkgName: String?, action: String?) {
        BridgeLogger.info(TAG, "Package event $action for ${pkgName ?: "unknown"}; rescanning...")
        scanExtensionsAsync()
    }

    fun setExtensionEnabled(pkgName: String, enabled: Boolean) {
        prefs.setExtensionEnabled(pkgName, enabled)
        _extensions.value = _extensions.value.map { ext ->
            if (ext.pkgName == pkgName) ext.copy(isEnabled = enabled) else ext
        }
        BridgeLogger.info(TAG, "${if (enabled) "Enabled" else "Disabled"} extension $pkgName")
    }

    override fun getEnabledSources(): List<LoadedAnimeSource> {
        return _extensions.value
            .filter { it.isEnabled && it.errorMessage == null }
            .flatMap { it.sources }
    }

    fun findSource(sourceId: Long): LoadedAnimeSource? {
        return _extensions.value
            .filter { it.isEnabled && it.errorMessage == null }
            .flatMap { it.sources }
            .firstOrNull { it.id == sourceId }
            ?: _extensions.value.flatMap { it.sources }.firstOrNull { it.id == sourceId }
    }

    override suspend fun search(query: String, sourceId: Long?): List<NormalizedAnimeDto> =
        withContext(Dispatchers.IO) {
            val targets = if (sourceId != null) {
                listOfNotNull(findSource(sourceId))
            } else {
                getEnabledSources()
            }
            if (targets.isEmpty()) return@withContext emptyList()

            supervisorScope {
                targets.map { loaded ->
                    async {
                        try {
                            val src = loaded.source
                            val page = if (query.isBlank() && src is AnimeCatalogueSource) {
                                src.getPopularAnime(1)
                            } else {
                                src.getSearchAnime(1, query, src.getFilterList())
                            }
                            val baseUrl = (src as? AnimeHttpSource)?.baseUrl
                            page.animes.map { anime ->
                                NormalizedAnimeDto(
                                    sourceId = loaded.id.toString(),
                                    sourceName = loaded.name,
                                    lang = loaded.lang,
                                    title = anime.title,
                                    url = normalizeMediaUrl(anime.url, baseUrl),
                                    thumbnailUrl = anime.thumbnail_url,
                                    author = anime.author,
                                    genre = anime.genre,
                                    status = anime.status,
                                    description = anime.description,
                                )
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            BridgeLogger.warn(TAG, "Search failed in ${loaded.name}: ${e.message}")
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
        }

    override suspend fun getEpisodes(sourceId: Long, animeUrl: String): List<NormalizedEpisodeDto> =
        withContext(Dispatchers.IO) {
            val loaded = findSource(sourceId)
                ?: throw IllegalArgumentException("Source $sourceId not found")
            val src = loaded.source
            val baseUrl = (src as? AnimeHttpSource)?.baseUrl
            val anime = SAnime.create().apply {
                url = normalizeMediaUrl(animeUrl, baseUrl)
            }
            val episodes = try {
                src.getEpisodeList(anime)
            } catch (_: UnsupportedOperationException) {
                src.getAnimeEpisodeUpdate(anime, emptyList(), fetchDetails = false, fetchEpisodes = true).episodes
            }
            episodes.map { ep ->
                NormalizedEpisodeDto(
                    sourceId = loaded.id.toString(),
                    name = ep.name,
                    url = normalizeMediaUrl(ep.url, baseUrl),
                    episodeNumber = ep.episode_number,
                    dateUpload = ep.date_upload,
                    scanlator = ep.scanlator,
                    fillermark = ep.fillermark,
                )
            }
        }

    override suspend fun getVideos(
        sourceId: Long,
        episodeUrl: String,
        serverPort: Int,
        baseUrl: String,
    ): List<NormalizedVideoDto> = withContext(Dispatchers.IO) {
        val loaded = findSource(sourceId)
            ?: throw IllegalArgumentException("Source $sourceId not found")
        val src = loaded.source
        val sourceBaseUrl = (src as? AnimeHttpSource)?.baseUrl
        val episode = SEpisode.create().apply {
            url = normalizeMediaUrl(episodeUrl, sourceBaseUrl)
        }

        val rawVideos = fetchRawVideos(src, episode)
        val resolvedVideos = rawVideos.map { video ->
            val resolved = if (!video.initialized && src is AnimeHttpSource) {
                try {
                    src.resolveVideo(video) ?: video
                } catch (_: Throwable) {
                    video
                }
            } else {
                video
            }
            if (resolved.usesHttpServer() && src is AnimeHttpSource) {
                val server = activeHttpServers.getOrPut(loaded.id) {
                    src.createHttpServer()?.also {
                        try {
                            it.start()
                        } catch (_: Throwable) {
                        }
                    } ?: HttpServer()
                }
                if (server.listeningPort > 0) {
                    resolved.copyHttpServer(server.listeningPort)
                } else {
                    resolved
                }
            } else {
                resolved
            }
        }

        val sourceDefaultHeaders = (src as? AnimeHttpSource)?.headers
        resolvedVideos.filter { it.videoUrl.isNotBlank() }.map { video ->
            val headerMap = LinkedHashMap<String, String>()
            sourceDefaultHeaders?.forEach { (k, v) -> headerMap[k] = v }
            video.headers?.forEach { (k, v) -> headerMap[k] = v }

            val encodedUrl = URLEncoder.encode(video.videoUrl, "UTF-8")
            val encodedHeaders = URLEncoder.encode(Json.encodeToString(headerMap), "UTF-8")
            val cleanBase = baseUrl.trimEnd('/')
            val proxyUrl = "$cleanBase/proxy?url=$encodedUrl&headers=$encodedHeaders"

            NormalizedVideoDto(
                sourceId = loaded.id.toString(),
                quality = video.videoTitle.ifBlank { "Default" },
                videoTitle = video.videoTitle.ifBlank { "Default" },
                videoUrl = video.videoUrl,
                proxyUrl = proxyUrl,
                resolution = video.resolution,
                headers = headerMap,
                subtitleTracks = video.subtitleTracks.map { NormalizedTrackDto(it.url, it.lang) },
                audioTracks = video.audioTracks.map { NormalizedTrackDto(it.url, it.lang) },
            )
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun fetchRawVideos(src: AnimeSource, episode: SEpisode): List<Video> {
        val hasHosters = checkHasHosters(src)
        if (hasHosters) {
            val hosters = try {
                src.getHosterList(episode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
            if (hosters.isNotEmpty()) {
                val out = mutableListOf<Video>()
                for (hoster in hosters) {
                    try {
                        val vids = hoster.videoList ?: src.getVideoList(hoster)
                        for (v in vids) {
                            val title = if (hoster.hosterName.isNotBlank() &&
                                !v.videoTitle.contains(hoster.hosterName, ignoreCase = true)
                            ) {
                                "${hoster.hosterName} - ${v.videoTitle.ifBlank { "Default" }}"
                            } else {
                                v.videoTitle.ifBlank { hoster.hosterName.ifBlank { "Default" } }
                            }
                            out.add(v.copy(videoTitle = title))
                        }
                    } catch (e: Throwable) {
                        BridgeLogger.warn(TAG, "Hoster '${hoster.hosterName}' failed: ${e.message}")
                    }
                }
                if (out.isNotEmpty()) return out
            }
        }

        return try {
            src.getVideoList(episode)
        } catch (e: Throwable) {
            val hosters = try {
                src.getHosterList(episode)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                throw e
            }
            if (hosters.isEmpty()) throw e
            hosters.flatMap { hoster ->
                try {
                    hoster.videoList ?: src.getVideoList(hoster)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }
    }

    private fun checkHasHosters(src: AnimeSource): Boolean {
        var current: Class<*>? = src::class.java
        while (current != null) {
            if (current.name == "eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource" ||
                current.name == "eu.kanade.tachiyomi.animesource.online.AnimeHttpSource" ||
                current.name == "eu.kanade.tachiyomi.animesource.AnimeCatalogueSource" ||
                current.name == "eu.kanade.tachiyomi.animesource.AnimeSource"
            ) {
                return false
            }
            if (current.declaredMethods.any {
                    it.name in listOf(
                        "getHosterList",
                        "hosterListRequest",
                        "hosterListParse",
                        "hosterListSelector",
                        "hosterFromElement",
                    )
                }
            ) {
                return true
            }
            current = current.superclass
        }
        return false
    }

    @SuppressLint("RestrictedApi")
    fun extractSourcePreferences(sourceId: Long): List<SourcePreferenceItem> {
        val loaded = findSource(sourceId) ?: return emptyList()
        val configurable = loaded.source as? ConfigurableAnimeSource ?: return emptyList()

        val themedContext = ContextThemeWrapper(context, androidx.appcompat.R.style.Theme_AppCompat_DayNight)
        val prefManager = PreferenceManager(themedContext).apply {
            sharedPreferencesName = "source_${loaded.id}"
            sharedPreferencesMode = Context.MODE_PRIVATE
        }
        val screen = prefManager.createPreferenceScreen(themedContext)

        if (Looper.myLooper() == Looper.getMainLooper()) {
            configurable.setupPreferenceScreen(screen)
        } else {
            val latch = java.util.concurrent.CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                try {
                    configurable.setupPreferenceScreen(screen)
                } finally {
                    latch.countDown()
                }
            }
            latch.await()
        }

        val sharedPrefs = context.getSharedPreferences("source_${loaded.id}", Context.MODE_PRIVATE)
        val items = mutableListOf<SourcePreferenceItem>()

        fun collect(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) {
                val pref = group.getPreference(i)
                if (pref is PreferenceGroup) {
                    collect(pref)
                    continue
                }
                val key = pref.key ?: continue
                val title = pref.title?.toString() ?: key
                val summary = pref.summary?.toString()

                when (pref) {
                    is TwoStatePreference -> {
                        val current = if (sharedPrefs.contains(key)) {
                            sharedPrefs.getBoolean(key, pref.isChecked)
                        } else {
                            pref.isChecked
                        }
                        items.add(SourcePreferenceItem.SwitchPref(key, title, summary, current))
                    }
                    is ListPreference -> {
                        val entries = pref.entries?.map { it.toString() } ?: emptyList()
                        val entryValues = pref.entryValues?.map { it.toString() } ?: emptyList()
                        val current = sharedPrefs.getString(key, pref.value)
                            ?: entryValues.firstOrNull().orEmpty()
                        items.add(
                            SourcePreferenceItem.ListPref(
                                key = key,
                                title = title,
                                summary = summary?.replace("%s", entries.getOrNull(entryValues.indexOf(current)) ?: current),
                                entries = entries,
                                entryValues = entryValues,
                                value = current,
                            ),
                        )
                    }
                    is MultiSelectListPreference -> {
                        val entries = pref.entries?.map { it.toString() } ?: emptyList()
                        val entryValues = pref.entryValues?.map { it.toString() } ?: emptyList()
                        val current = sharedPrefs.getStringSet(key, pref.values) ?: emptySet()
                        items.add(
                            SourcePreferenceItem.MultiSelectPref(
                                key = key,
                                title = title,
                                summary = summary,
                                entries = entries,
                                entryValues = entryValues,
                                values = current,
                            ),
                        )
                    }
                    is EditTextPreference -> {
                        val current = sharedPrefs.getString(key, pref.text) ?: ""
                        items.add(
                            SourcePreferenceItem.TextPref(
                                key = key,
                                title = title,
                                summary = summary?.replace("%s", current),
                                value = current,
                            ),
                        )
                    }
                    is Preference -> {
                        // Informational or unsupported custom preference; ignore safely
                    }
                }
            }
        }

        collect(screen)
        return items
    }

    fun updateSourcePreferenceBoolean(sourceId: Long, key: String, value: Boolean) {
        context.getSharedPreferences("source_$sourceId", Context.MODE_PRIVATE)
            .edit().putBoolean(key, value).apply()
    }

    fun updateSourcePreferenceString(sourceId: Long, key: String, value: String) {
        context.getSharedPreferences("source_$sourceId", Context.MODE_PRIVATE)
            .edit().putString(key, value).apply()
    }

    fun updateSourcePreferenceStringSet(sourceId: Long, key: String, values: Set<String>) {
        context.getSharedPreferences("source_$sourceId", Context.MODE_PRIVATE)
            .edit().putStringSet(key, values).apply()
    }

    fun installLocalApk(uri: Uri): Result<String> {
        return try {
            val installDir = File(context.cacheDir, "installs").apply { mkdirs() }
            val outFile = File(installDir, "extension_${System.currentTimeMillis()}.apk")
            context.contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return Result.failure(IllegalStateException("Unable to open selected APK file"))

            val pkgInfo = context.packageManager.getPackageArchiveInfo(outFile.absolutePath, packageFlags)
                ?: run {
                    outFile.delete()
                    return Result.failure(IllegalArgumentException("Selected file is not a valid Android APK"))
                }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            BridgeLogger.info(TAG, "Launched installer for ${pkgInfo.packageName}")
            Result.success(pkgInfo.packageName)
        } catch (e: Throwable) {
            BridgeLogger.error(TAG, "APK install failed: ${e.message}")
            Result.failure(e)
        }
    }

    fun uninstallExtension(pkgName: String) {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkgName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        BridgeLogger.info(TAG, "Launched uninstall prompt for $pkgName")
    }

    private fun isAniyomiExtensionPackage(pkgInfo: PackageInfo): Boolean {
        val hasFeature = pkgInfo.reqFeatures.orEmpty().any {
            it.name == EXTENSION_FEATURE || it.name == LEGACY_EXTENSION_FEATURE
        }
        if (hasFeature) return true
        val meta = pkgInfo.applicationInfo?.metaData ?: return false
        return meta.containsKey(METADATA_SOURCE_CLASS) ||
            meta.containsKey(EXTENSION_FEATURE) ||
            meta.containsKey(LEGACY_EXTENSION_FEATURE)
    }

    private fun loadExtension(pm: PackageManager, pkgInfo: PackageInfo): DiscoveredExtension {
        val appInfo = pkgInfo.applicationInfo
            ?: return DiscoveredExtension(
                pkgName = pkgInfo.packageName,
                name = pkgInfo.packageName,
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
                libVersion = 0.0,
                lang = "",
                isNsfw = false,
                icon = null,
                isEnabled = false,
                errorMessage = "Missing ApplicationInfo",
            )

        val pkgName = pkgInfo.packageName
        val meta = appInfo.metaData
        val rawName = meta?.getString(METADATA_NAME)
            ?: pm.getApplicationLabel(appInfo).toString()
        val extName = rawName
            .substringAfter("Aniyomi: ")
            .substringAfter("AniZen: ")
            .ifBlank { pkgName }
        val versionName = pkgInfo.versionName.orEmpty()
        val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
        val icon = try {
            appInfo.loadIcon(pm)
        } catch (_: Throwable) {
            null
        }
        val isNsfw = (meta?.getInt(METADATA_NSFW, 0) == 1) ||
            (meta?.getInt(METADATA_CONTENT_WARNING, 0) ?: 0) > 0

        val libVersion = meta?.getInt(METADATA_EXTENSION_LIB, 0)?.takeUnless { it == 0 }?.toDouble()
            ?: versionName.substringBeforeLast('.').toDoubleOrNull()
        if (libVersion == null || libVersion < LIB_VERSION_MIN || libVersion >= LIB_VERSION_MAX + 1.0) {
            return DiscoveredExtension(
                pkgName = pkgName,
                name = extName,
                versionName = versionName,
                versionCode = versionCode,
                libVersion = libVersion ?: 0.0,
                lang = "",
                isNsfw = isNsfw,
                icon = icon,
                isEnabled = prefs.isExtensionEnabled(pkgName),
                errorMessage = "Incompatible libVersion ($libVersion). Supported: $LIB_VERSION_MIN..$LIB_VERSION_MAX.",
            )
        }

        val sourceClassesRaw = meta?.getString(METADATA_SOURCE_CLASS)
        if (sourceClassesRaw.isNullOrBlank()) {
            return DiscoveredExtension(
                pkgName = pkgName,
                name = extName,
                versionName = versionName,
                versionCode = versionCode,
                libVersion = libVersion,
                lang = "",
                isNsfw = isNsfw,
                icon = icon,
                isEnabled = prefs.isExtensionEnabled(pkgName),
                errorMessage = "Missing tachiyomi.animeextension.class metadata",
            )
        }

        val optDir = File(context.codeCacheDir, "ext_opt/$pkgName").apply { mkdirs() }.absolutePath
        val parentLoader = AniyomiExtensionManager::class.java.classLoader!!

        val classLoader = try {
            ChildFirstDexClassLoader(
                dexPath = appInfo.sourceDir,
                optimizedDirectory = optDir,
                librarySearchPath = appInfo.nativeLibraryDir,
                parent = parentLoader,
            )
        } catch (e: Throwable) {
            BridgeLogger.error(TAG, "DexClassLoader creation failed for $pkgName: ${e.message}")
            return DiscoveredExtension(
                pkgName = pkgName,
                name = extName,
                versionName = versionName,
                versionCode = versionCode,
                libVersion = libVersion,
                lang = "",
                isNsfw = isNsfw,
                icon = icon,
                isEnabled = prefs.isExtensionEnabled(pkgName),
                errorMessage = "ClassLoader error: ${e.message}",
            )
        }

        val loadedSources = mutableListOf<LoadedAnimeSource>()
        var loadError: String? = null

        val classNames = sourceClassesRaw.split(";").map { raw ->
            val trimmed = raw.trim()
            if (trimmed.startsWith(".")) pkgName + trimmed else trimmed
        }.filter { it.isNotBlank() }

        for (className in classNames) {
            try {
                val instance = instantiateSourceClass(className, classLoader, appInfo.sourceDir, appInfo.nativeLibraryDir, parentLoader)
                val sourcesList = when (instance) {
                    is AnimeSource -> listOf(instance)
                    is AnimeSourceFactory -> instance.createSources()
                    else -> throw IllegalStateException("Unsupported source type: ${instance.javaClass.name}")
                }
                sourcesList.forEach { src ->
                    val supportsLatest = (src as? AnimeCatalogueSource)?.supportsLatest ?: false
                    val baseUrl = (src as? AnimeHttpSource)?.baseUrl.orEmpty()
                    loadedSources.add(
                        LoadedAnimeSource(
                            id = src.id,
                            name = src.name,
                            lang = src.lang,
                            supportsLatest = supportsLatest,
                            baseUrl = baseUrl,
                            pkgName = pkgName,
                            isConfigurable = src is ConfigurableAnimeSource,
                            source = src,
                        ),
                    )
                }
            } catch (e: Throwable) {
                loadError = "Failed loading $className: ${e.javaClass.simpleName}: ${e.message}"
                BridgeLogger.error(TAG, "$pkgName -> $loadError")
            }
        }

        val langs = loadedSources.map { it.lang }.filter { it.isNotBlank() }.toSet()
        val lang = when (langs.size) {
            0 -> ""
            1 -> langs.first()
            else -> "all"
        }

        return DiscoveredExtension(
            pkgName = pkgName,
            name = extName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            lang = lang,
            isNsfw = isNsfw,
            icon = icon,
            isEnabled = prefs.isExtensionEnabled(pkgName),
            errorMessage = if (loadedSources.isEmpty()) loadError else null,
            sources = loadedSources,
        )
    }

    private fun instantiateSourceClass(
        className: String,
        primaryLoader: ClassLoader,
        apkPath: String,
        nativeLibDir: String?,
        parentLoader: ClassLoader,
    ): Any {
        return try {
            Class.forName(className, false, primaryLoader).getDeclaredConstructor().newInstance()
        } catch (_: LinkageError) {
            val fallback = PathClassLoader(apkPath, nativeLibDir, parentLoader)
            Class.forName(className, false, fallback).getDeclaredConstructor().newInstance()
        }
    }

    companion object {
        private const val TAG = "ExtensionManager"
        private const val EXTENSION_FEATURE = "tachiyomi.animeextension"
        private const val LEGACY_EXTENSION_FEATURE = "aniyomi.extension"
        private const val METADATA_SOURCE_CLASS = "tachiyomi.animeextension.class"
        private const val METADATA_NSFW = "tachiyomi.animeextension.nsfw"
        private const val METADATA_NAME = "aniyomix.name"
        private const val METADATA_EXTENSION_LIB = "aniyomix.extensionLib"
        private const val METADATA_CONTENT_WARNING = "aniyomix.contentWarning"
        private const val LIB_VERSION_MIN = 12.0
        private const val LIB_VERSION_MAX = 17.0
    }
}
