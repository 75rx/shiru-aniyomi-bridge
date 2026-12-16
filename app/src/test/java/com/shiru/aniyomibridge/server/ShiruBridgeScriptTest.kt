package com.shiru.aniyomibridge.server

import com.shiru.aniyomibridge.runtime.DiscoveredExtension
import com.shiru.aniyomibridge.runtime.ExtensionBridge
import com.shiru.aniyomibridge.runtime.LoadedAnimeSource
import com.shiru.aniyomibridge.runtime.NormalizedAnimeDto
import com.shiru.aniyomibridge.runtime.NormalizedEpisodeDto
import com.shiru.aniyomibridge.runtime.NormalizedVideoDto
import eu.kanade.tachiyomi.animesource.AnimeSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.net.ServerSocket

class ShiruBridgeScriptTest {

    @Test
    fun `buildIndexJson strictly satisfies Shiru validateConfig contract`() {
        val raw = ShiruBridgeScript.buildIndexJson(port = 8765, baseUrl = "http://localhost:8765")
        val arr = Json.parseToJsonElement(raw).jsonArray
        assertTrue(arr.isNotEmpty())

        for (item in arr) {
            val obj = item.jsonObject
            for (requiredStr in listOf("id", "name", "version", "type", "main", "update")) {
                val value = obj[requiredStr]?.jsonPrimitive?.content.orEmpty()
                assertTrue("Missing/blank $requiredStr", value.isNotBlank())
            }
            val name = obj["name"]!!.jsonPrimitive.content
            assertTrue("Shiru max name length is 16 chars, was ${name.length}", name.length <= 16)
            assertEquals("torrent", obj["type"]!!.jsonPrimitive.content)

            val settings = obj["settings"]!!.jsonArray
            for (settingElem in settings) {
                val setting = settingElem.jsonObject
                val key = setting["key"]!!.jsonPrimitive.content
                val label = setting["label"]!!.jsonPrimitive.content
                val type = setting["type"]!!.jsonPrimitive.content
                assertTrue(key.isNotBlank() && key.length <= 100)
                assertTrue(label.isNotBlank() && label.length <= 35)
                assertTrue(type in setOf("text", "toggle", "dropdown", "multiselect"))
                setting["description"]?.jsonPrimitive?.content?.let { desc ->
                    assertTrue(desc.length <= 300)
                }

                when (type) {
                    "dropdown" -> {
                        val options = setting["options"]!!.jsonArray
                        assertTrue(options.isNotEmpty())
                        val values = options.map { opt ->
                            val o = opt.jsonObject
                            val optLabel = o["label"]!!.jsonPrimitive.content
                            val optVal = o["value"]!!.jsonPrimitive.content
                            assertTrue(optLabel.isNotBlank() && optLabel.length <= 50)
                            assertTrue(optVal.isNotBlank() && optVal.length <= 100)
                            optVal
                        }
                        if ("default" in setting) {
                            assertTrue(setting["default"]!!.jsonPrimitive.content in values)
                        }
                    }
                    "toggle" -> {
                        if ("default" in setting) {
                            assertTrue(setting["default"]!!.jsonPrimitive.booleanOrNull != null)
                        }
                    }
                    "text" -> {
                        if ("default" in setting) {
                            assertTrue(setting["default"]!!.jsonPrimitive.isString)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `buildBridgeJs injects loopback base url and implements Shiru AbstractSource contract`() {
        val js = ShiruBridgeScript.buildBridgeJs(port = 9001, baseUrl = "http://localhost:9001")
        assertTrue(js.contains("const BASE_URL = 'http://localhost:9001';"))
        assertFalse(js.contains("__BRIDGE_BASE_URL__"))
        assertFalse(js.contains("__BRIDGE_PORT__"))
        assertTrue(js.contains("export default new class AniyomiBridgeSource"))
        assertTrue(js.contains("async validate()"))
        assertTrue(js.contains("async single(query)"))
        assertTrue(js.contains("async batch()"))
        assertTrue(js.contains("async movie(query)"))
        assertTrue(js.contains("/health"))
        assertTrue(js.contains("/search?"))
        assertTrue(js.contains("/episodes?"))
        assertTrue(js.contains("/videos?"))
    }

    @Test
    fun `live BridgeHttpServer and JS extension execute end-to-end under Node ESM runtime`() {
        val nodeBin = listOf("/usr/bin/node", "/usr/local/bin/node").firstOrNull { File(it).canExecute() }
        Assume.assumeNotNull("Node binary not available", nodeBin)

        val dummySource = mockk<AnimeSource>(relaxed = true) {
            every { id } returns 42L
            every { name } returns "MockSource"
            every { lang } returns "en"
        }
        val bridge = mockk<ExtensionBridge>()
        every { bridge.extensions } returns MutableStateFlow(emptyList())
        every { bridge.getEnabledSources() } returns listOf(
            LoadedAnimeSource(
                id = 42L,
                name = "MockSource",
                lang = "en",
                supportsLatest = false,
                baseUrl = "https://mock.example",
                pkgName = "eu.kanade.tachiyomi.animeextension.en.mock",
                isConfigurable = false,
                source = dummySource,
            ),
        )
        coEvery { bridge.search("Sousou no Frieren", null) } returns listOf(
            NormalizedAnimeDto(
                sourceId = "42",
                sourceName = "MockSource",
                lang = "en",
                title = "Sousou no Frieren",
                url = "/anime/frieren",
            ),
        )
        coEvery { bridge.getEpisodes(42L, "/anime/frieren") } returns listOf(
            NormalizedEpisodeDto(
                sourceId = "42",
                name = "Episode 3",
                url = "/ep/3",
                episodeNumber = 3f,
                dateUpload = 0L,
            ),
        )
        coEvery { bridge.getVideos(42L, "/ep/3", any(), any()) } returns listOf(
            NormalizedVideoDto(
                sourceId = "42",
                quality = "1080p",
                videoTitle = "1080p",
                videoUrl = "https://cdn.example/frieren-03.mp4",
                proxyUrl = "http://127.0.0.1:8765/proxy?url=https%3A%2F%2Fcdn.example%2Ffrieren-03.mp4",
                headers = mapOf("Referer" to "https://mock.example/"),
            ),
        )

        val port = ServerSocket(0).use { it.localPort }
        val server = BridgeHttpServer(bridge) { OkHttpClient() }
        server.start(port)
        val tempJs = File.createTempFile("shiru_bridge_test_", ".mjs")
        try {
            val nodeScript = """
                import assert from 'node:assert/strict';
                import fs from 'node:fs';
                const manifestRes = await fetch('http://127.0.0.1:$port/shiru/index.json', { cache: 'reload' });
                assert.equal(manifestRes.status, 200);
                assert.equal(manifestRes.headers.get('access-control-allow-origin'), '*');
                assert.equal(manifestRes.headers.get('access-control-allow-private-network'), 'true');
                const manifest = await manifestRes.json();
                assert.ok(Array.isArray(manifest) && manifest.length === 1);
                const codeRes = await fetch(manifest[0].main, { cache: 'reload' });
                assert.equal(codeRes.status, 200);
                const code = await codeRes.text();
                fs.writeFileSync('${tempJs.absolutePath.replace("\\", "\\\\")}', code, 'utf8');
                const mod = await import('file://${tempJs.absolutePath.replace("\\", "/")}');
                const src = mod.default;
                assert.equal(await src.validate(), true);
                const singles = await src.single({ titles: ['Sousou no Frieren'], episode: 3, resolution: '1080' });
                assert.equal(singles.length, 1);
                assert.equal(singles[0].accuracy, 'high');
                assert.match(singles[0].hash, /^[0-9a-f]{40}${'$'}/);
                assert.ok(singles[0].seeders >= 750);
                assert.deepEqual(await src.batch(), []);
                console.log('SHIRU_E2E_OK');
            """.trimIndent()

            val proc = ProcessBuilder(nodeBin!!, "--input-type=module", "-e", nodeScript)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("Node script output:\n$output", 0, exitCode)
            assertTrue(output.contains("SHIRU_E2E_OK"))
        } finally {
            tempJs.delete()
            server.stop()
        }
    }
}
