package com.shiru.aniyomibridge.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shiru.aniyomibridge.runtime.AniyomiExtensionManager
import com.shiru.aniyomibridge.runtime.BridgeLogEntry
import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.BridgePreferences
import com.shiru.aniyomibridge.runtime.DiscoveredExtension
import com.shiru.aniyomibridge.runtime.NormalizedAnimeDto
import com.shiru.aniyomibridge.runtime.NormalizedEpisodeDto
import com.shiru.aniyomibridge.runtime.NormalizedVideoDto
import com.shiru.aniyomibridge.runtime.SourcePreferenceItem
import com.shiru.aniyomibridge.service.BridgeForegroundService
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Serializable
data class CustomRepoExtensionEntry(
    val name: String = "",
    val pkg: String = "",
    val apk: String = "",
    val lang: String = "",
    val version: String = "",
)

data class DiagnosticTestState(
    val isSearching: Boolean = false,
    val animeResults: List<NormalizedAnimeDto> = emptyList(),
    val selectedAnime: NormalizedAnimeDto? = null,
    val isLoadingEpisodes: Boolean = false,
    val episodes: List<NormalizedEpisodeDto> = emptyList(),
    val selectedEpisode: NormalizedEpisodeDto? = null,
    val isLoadingVideos: Boolean = false,
    val videos: List<NormalizedVideoDto> = emptyList(),
    val error: String? = null,
)

class BridgeViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs: BridgePreferences = Injekt.get()
    private val extManager: AniyomiExtensionManager = Injekt.get()
    private val networkHelper: NetworkHelper = Injekt.get()
    private val json: Json = Injekt.get()

    val configuredPort: StateFlow<Int> = prefs.port
    val customRepos: StateFlow<List<String>> = prefs.customRepos
    val extensions: StateFlow<List<DiscoveredExtension>> = extManager.extensions
    val isScanning: StateFlow<Boolean> = extManager.isScanning
    val logs: StateFlow<List<BridgeLogEntry>> = BridgeLogger.logs

    val isServerRunning: StateFlow<Boolean> = BridgeForegroundService.isRunning
    val activePort: StateFlow<Int> = BridgeForegroundService.activePort
    val serverError: StateFlow<String?> = BridgeForegroundService.lastError

    private val _batteryExempt = MutableStateFlow(checkBatteryExempt())
    val batteryExempt: StateFlow<Boolean> = _batteryExempt.asStateFlow()

    private val _diagnosticState = MutableStateFlow(DiagnosticTestState())
    val diagnosticState: StateFlow<DiagnosticTestState> = _diagnosticState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _repoEntries = MutableStateFlow<Map<String, List<CustomRepoExtensionEntry>>>(emptyMap())
    val repoEntries: StateFlow<Map<String, List<CustomRepoExtensionEntry>>> = _repoEntries.asStateFlow()

    fun refreshBatteryStatus() {
        _batteryExempt.value = checkBatteryExempt()
    }

    private fun checkBatteryExempt(): Boolean {
        val pm = getApplication<Application>().getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(getApplication<Application>().packageName)
    }

    fun requestBatteryExemption() {
        val ctx = getApplication<Application>()
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${ctx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    fun toggleServer(start: Boolean) {
        prefs.setAutoStartEnabled(start)
        val ctx = getApplication<Application>()
        if (start) {
            BridgeForegroundService.start(ctx, configuredPort.value)
        } else {
            BridgeForegroundService.stop(ctx)
        }
    }

    fun updatePort(portInput: String) {
        val parsed = portInput.toIntOrNull()
        if (parsed == null || parsed !in 1024..65535) {
            _statusMessage.value = "Port must be between 1024 and 65535"
            return
        }
        val saved = prefs.setPort(parsed)
        if (isServerRunning.value) {
            BridgeForegroundService.start(getApplication(), saved)
        }
        _statusMessage.value = "Bridge port set to $saved"
    }

    fun rescanExtensions() {
        extManager.scanExtensionsAsync()
    }

    fun setExtensionEnabled(pkgName: String, enabled: Boolean) {
        extManager.setExtensionEnabled(pkgName, enabled)
    }

    fun uninstallExtension(pkgName: String) {
        extManager.uninstallExtension(pkgName)
    }

    fun installLocalApk(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = extManager.installLocalApk(uri)
            result.onFailure { err ->
                _statusMessage.value = err.message ?: "Failed to install APK"
            }
        }
    }

    fun loadSourcePreferences(sourceId: Long): List<SourcePreferenceItem> {
        return extManager.extractSourcePreferences(sourceId)
    }

    fun saveSourceBoolean(sourceId: Long, key: String, value: Boolean) {
        extManager.updateSourcePreferenceBoolean(sourceId, key, value)
    }

    fun saveSourceString(sourceId: Long, key: String, value: String) {
        extManager.updateSourcePreferenceString(sourceId, key, value)
    }

    fun saveSourceStringSet(sourceId: Long, key: String, values: Set<String>) {
        extManager.updateSourcePreferenceStringSet(sourceId, key, values)
    }

    fun addCustomRepo(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            _statusMessage.value = "Enter a valid http:// or https:// JSON URL"
            return
        }
        prefs.addCustomRepo(trimmed)
        fetchCustomRepo(trimmed)
    }

    fun removeCustomRepo(url: String) {
        prefs.removeCustomRepo(url)
        _repoEntries.value = _repoEntries.value - url
    }

    fun fetchCustomRepo(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resp = networkHelper.nonCloudflareClient.newCall(GET(url)).awaitSuccess()
                val body = resp.use { it.body.string() }
                val list = json.decodeFromString<List<CustomRepoExtensionEntry>>(body)
                _repoEntries.value = _repoEntries.value + (url to list)
                BridgeLogger.info("Repo", "Loaded ${list.size} entry(ies) from $url")
            } catch (e: Throwable) {
                BridgeLogger.warn("Repo", "Failed fetching repo $url: ${e.message}")
                _statusMessage.value = "Failed loading repo: ${e.message}"
            }
        }
    }

    fun runTestSearch(query: String, sourceId: Long?) {
        viewModelScope.launch {
            _diagnosticState.value = DiagnosticTestState(isSearching = true)
            try {
                val results = extManager.search(query, sourceId)
                _diagnosticState.value = DiagnosticTestState(
                    isSearching = false,
                    animeResults = results,
                )
            } catch (e: Throwable) {
                _diagnosticState.value = DiagnosticTestState(
                    isSearching = false,
                    error = e.message ?: "Search failed",
                )
            }
        }
    }

    fun loadTestEpisodes(anime: NormalizedAnimeDto) {
        viewModelScope.launch {
            _diagnosticState.value = _diagnosticState.value.copy(
                selectedAnime = anime,
                isLoadingEpisodes = true,
                episodes = emptyList(),
                selectedEpisode = null,
                videos = emptyList(),
                error = null,
            )
            try {
                val eps = extManager.getEpisodes(anime.sourceId.toLong(), anime.url)
                _diagnosticState.value = _diagnosticState.value.copy(
                    isLoadingEpisodes = false,
                    episodes = eps,
                )
            } catch (e: Throwable) {
                _diagnosticState.value = _diagnosticState.value.copy(
                    isLoadingEpisodes = false,
                    error = e.message ?: "Failed to load episodes",
                )
            }
        }
    }

    fun loadTestVideos(episode: NormalizedEpisodeDto) {
        viewModelScope.launch {
            _diagnosticState.value = _diagnosticState.value.copy(
                selectedEpisode = episode,
                isLoadingVideos = true,
                videos = emptyList(),
                error = null,
            )
            try {
                val port = if (isServerRunning.value) activePort.value else configuredPort.value
                val vids = extManager.getVideos(episode.sourceId.toLong(), episode.url, port)
                _diagnosticState.value = _diagnosticState.value.copy(
                    isLoadingVideos = false,
                    videos = vids,
                )
            } catch (e: Throwable) {
                _diagnosticState.value = _diagnosticState.value.copy(
                    isLoadingVideos = false,
                    error = e.message ?: "Failed to resolve videos",
                )
            }
        }
    }

    fun clearLogs() = BridgeLogger.clear()

    fun consumeStatusMessage() {
        _statusMessage.value = null
    }
}
