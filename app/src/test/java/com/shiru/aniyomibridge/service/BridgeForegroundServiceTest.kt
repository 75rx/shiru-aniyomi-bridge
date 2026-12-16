package com.shiru.aniyomibridge.service

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.shiru.aniyomibridge.runtime.BridgePreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.ServerSocket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BridgeForegroundServiceTest {

    @Before
    fun setUp() {
        val prefs = Injekt.get<BridgePreferences>()
        prefs.setPort(ServerSocket(0).use { it.localPort })
    }

    @Test
    fun `BridgeForegroundService starts Ktor server asynchronously and stops cleanly without main thread crash`() {
        val controller = Robolectric.buildService(BridgeForegroundService::class.java)
        val service = controller.create().get()
        val testPort = ServerSocket(0).use { it.localPort }

        val startIntent = Intent(ApplicationProvider.getApplicationContext(), BridgeForegroundService::class.java).apply {
            putExtra("extra_port", testPort)
        }
        service.onStartCommand(startIntent, 0, 1)

        val deadline = System.currentTimeMillis() + 5000
        while (!BridgeForegroundService.isRunning.value &&
            BridgeForegroundService.lastError.value == null &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(50)
        }

        assertNull("Unexpected service error: ${BridgeForegroundService.lastError.value}", BridgeForegroundService.lastError.value)
        assertTrue(BridgeForegroundService.isRunning.value)

        val stopIntent = Intent(ApplicationProvider.getApplicationContext(), BridgeForegroundService::class.java).apply {
            action = "com.shiru.aniyomibridge.STOP"
        }
        service.onStartCommand(stopIntent, 0, 2)
        assertFalse(BridgeForegroundService.isRunning.value)
        controller.destroy()
    }
}
