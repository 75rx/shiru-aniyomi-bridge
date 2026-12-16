package com.shiru.aniyomibridge.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class ShiruSettingOption(
    val label: String,
    val value: String,
)

@Serializable
data class ShiruSettingConfig(
    val type: String,
    val key: String,
    val label: String,
    val description: String? = null,
    val placeholder: String? = null,
    val default: JsonElement? = null,
    val options: List<ShiruSettingOption>? = null,
)

@Serializable
data class ShiruSourceConfig(
    val id: String,
    val name: String,
    val version: String,
    val main: String,
    val update: String,
    val type: String,
    val speed: String,
    val accuracy: String,
    val description: String,
    val settings: List<ShiruSettingConfig>,
)

object ShiruBridgeScript {
    private val prettyJson = Json {
        prettyPrint = true
        explicitNulls = false
    }

    fun buildIndexJson(
        port: Int,
        baseUrl: String = "http://localhost:$port",
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val config = listOf(
            ShiruSourceConfig(
                id = "aniyomi-bridge",
                name = "Aniyomi Bridge",
                version = "1.0.1",
                main = "$cleanBase/shiru/bridge.js",
                update = "$cleanBase/shiru/index.json",
                type = "torrent",
                speed = "moderate",
                accuracy = "medium",
                description = "Local runtime bridge connecting Shiru to Aniyomi-compatible extension APKs installed on this device.",
                settings = listOf(
                    ShiruSettingConfig(
                        type = "text",
                        key = "sourceId",
                        label = "Filter Source ID",
                        placeholder = "Leave blank for all enabled sources",
                        description = "Optional Aniyomi source ID to restrict queries.",
                    ),
                    ShiruSettingConfig(
                        type = "dropdown",
                        key = "preferredQuality",
                        label = "Preferred Quality",
                        default = JsonPrimitive("1080"),
                        options = listOf(
                            ShiruSettingOption("1080p", "1080"),
                            ShiruSettingOption("720p", "720"),
                            ShiruSettingOption("480p", "480"),
                            ShiruSettingOption("Any", "any"),
                        ),
                    ),
                    ShiruSettingConfig(
                        type = "toggle",
                        key = "alwaysProxy",
                        label = "Always Proxy Streams",
                        default = JsonPrimitive(true),
                        description = "Routes streams through the local bridge to inject Referer, User-Agent, and cookies.",
                    ),
                ),
            ),
        )
        return prettyJson.encodeToString(config)
    }

    fun buildBridgeJs(
        port: Int,
        baseUrl: String = "http://localhost:$port",
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val stream = ShiruBridgeScript::class.java.getResourceAsStream("/shiru_bridge.js")
            ?: error("Missing /shiru_bridge.js resource")
        val template = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return template
            .replace("__BRIDGE_BASE_URL__", cleanBase)
            .replace("__BRIDGE_PORT__", port.toString())
    }
}
