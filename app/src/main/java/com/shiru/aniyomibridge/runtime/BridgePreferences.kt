package com.shiru.aniyomibridge.runtime

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class BridgePreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE)

    private val _port = MutableStateFlow(loadPort())
    val port: StateFlow<Int> = _port.asStateFlow()

    private val _customRepos = MutableStateFlow(loadCustomRepos())
    val customRepos: StateFlow<List<String>> = _customRepos.asStateFlow()

    private fun loadPort(): Int = prefs.getInt(KEY_PORT, DEFAULT_PORT).coerceIn(1024, 65535)

    fun setPort(newPort: Int): Int {
        val valid = newPort.coerceIn(1024, 65535)
        prefs.edit().putInt(KEY_PORT, valid).apply()
        _port.value = valid
        return valid
    }

    fun isAutoStartEnabled(): Boolean {
        return prefs.getBoolean(KEY_AUTO_START, true)
    }

    fun setAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    fun isExtensionEnabled(pkgName: String): Boolean {
        return prefs.getBoolean("$KEY_EXT_ENABLED_PREFIX$pkgName", true)
    }

    fun setExtensionEnabled(pkgName: String, enabled: Boolean) {
        prefs.edit().putBoolean("$KEY_EXT_ENABLED_PREFIX$pkgName", enabled).apply()
    }

    private fun loadCustomRepos(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_REPOS, null) ?: return emptyList()
        return try {
            Json.decodeFromString<List<String>>(raw)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun addCustomRepo(url: String) {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) return
        val updated = (_customRepos.value + cleaned).distinct()
        saveCustomRepos(updated)
    }

    fun removeCustomRepo(url: String) {
        val updated = _customRepos.value.filterNot { it == url }
        saveCustomRepos(updated)
    }

    private fun saveCustomRepos(list: List<String>) {
        prefs.edit().putString(KEY_CUSTOM_REPOS, Json.encodeToString(list)).apply()
        _customRepos.value = list
    }

    companion object {
        const val DEFAULT_PORT = 18765
        private const val KEY_PORT = "server_port"
        private const val KEY_AUTO_START = "auto_start_bridge"
        private const val KEY_EXT_ENABLED_PREFIX = "ext_enabled_"
        private const val KEY_CUSTOM_REPOS = "custom_repo_urls"
    }
}
