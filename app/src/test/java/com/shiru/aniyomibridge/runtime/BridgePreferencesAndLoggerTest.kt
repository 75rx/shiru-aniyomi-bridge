package com.shiru.aniyomibridge.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BridgePreferencesAndLoggerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bridge_settings", Context.MODE_PRIVATE).edit().clear().commit()
        BridgeLogger.clear()
    }

    @Test
    fun `BridgePreferences defaults clamping persistence and repos behave correctly`() {
        val prefs = BridgePreferences(context)
        assertEquals(BridgePreferences.DEFAULT_PORT, prefs.port.value)
        assertTrue(prefs.isAutoStartEnabled())
        assertTrue(prefs.isExtensionEnabled("pkg.example"))
        assertTrue(prefs.customRepos.value.isEmpty())

        assertEquals(1024, prefs.setPort(80))
        assertEquals(65535, prefs.setPort(99999))
        assertEquals(9090, prefs.setPort(9090))

        prefs.setAutoStartEnabled(false)
        prefs.setExtensionEnabled("pkg.example", false)
        prefs.addCustomRepo("  https://repo.example/index.min.json  ")
        prefs.addCustomRepo("https://repo.example/index.min.json")
        prefs.addCustomRepo("   ")
        assertEquals(listOf("https://repo.example/index.min.json"), prefs.customRepos.value)

        // Verify persistence across new BridgePreferences instance
        val reloaded = BridgePreferences(context)
        assertEquals(9090, reloaded.port.value)
        assertFalse(reloaded.isAutoStartEnabled())
        assertFalse(reloaded.isExtensionEnabled("pkg.example"))
        assertEquals(listOf("https://repo.example/index.min.json"), reloaded.customRepos.value)

        reloaded.removeCustomRepo("https://repo.example/index.min.json")
        assertTrue(reloaded.customRepos.value.isEmpty())
    }

    @Test
    fun `BridgeLogger records levels sequentially caps buffer at 500 and clears`() {
        BridgeLogger.info("Test", "info msg")
        BridgeLogger.http("Test", "GET /health")
        BridgeLogger.warn("Test", "warn msg")
        BridgeLogger.error("Test", "error msg")

        val initial = BridgeLogger.logs.value
        assertEquals(4, initial.size)
        assertEquals(listOf(LogLevel.INFO, LogLevel.HTTP, LogLevel.WARN, LogLevel.ERROR), initial.map { it.level })
        assertTrue(initial[1].id > initial[0].id)

        repeat(550) { idx ->
            BridgeLogger.info("Bulk", "entry-$idx")
        }
        val capped = BridgeLogger.logs.value
        assertEquals(500, capped.size)
        assertEquals("entry-549", capped.last().message)

        BridgeLogger.clear()
        assertTrue(BridgeLogger.logs.value.isEmpty())
    }
}
