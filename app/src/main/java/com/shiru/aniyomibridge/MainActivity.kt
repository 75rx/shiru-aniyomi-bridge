package com.shiru.aniyomibridge

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shiru.aniyomibridge.runtime.BridgePreferences
import com.shiru.aniyomibridge.service.BridgeForegroundService
import com.shiru.aniyomibridge.ui.BridgeViewModel
import com.shiru.aniyomibridge.ui.screens.BridgeScreen
import com.shiru.aniyomibridge.ui.screens.DiagnosticsScreen
import com.shiru.aniyomibridge.ui.screens.ExtensionsScreen
import com.shiru.aniyomibridge.ui.theme.ShiruBridgeTheme
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MainActivity : ComponentActivity() {

    private var bridgeVm: BridgeViewModel? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val prefs = Injekt.get<BridgePreferences>()
        if (prefs.isAutoStartEnabled() && !BridgeForegroundService.isRunning.value) {
            BridgeForegroundService.start(this, prefs.port.value)
        }

        setContent {
            val vm: BridgeViewModel = viewModel()
            bridgeVm = vm
            ShiruBridgeTheme {
                BridgeAppScaffold(vm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bridgeVm?.refreshBatteryStatus()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BridgeAppScaffold(vm: BridgeViewModel) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val isRunning by vm.isServerRunning.collectAsState()
    val activePort by vm.activePort.collectAsState()
    val configuredPort by vm.configuredPort.collectAsState()
    val serverError by vm.serverError.collectAsState()
    val batteryExempt by vm.batteryExempt.collectAsState()
    val extensions by vm.extensions.collectAsState()
    val isScanning by vm.isScanning.collectAsState()
    val customRepos by vm.customRepos.collectAsState()
    val repoEntries by vm.repoEntries.collectAsState()
    val diagnosticState by vm.diagnosticState.collectAsState()
    val logs by vm.logs.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()

    val enabledSources = remember(extensions) {
        extensions.filter { it.isEnabled && it.errorMessage == null }.flatMap { it.sources }
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.installLocalApk(uri)
        }
    }

    LaunchedEffect(statusMessage) {
        val msg = statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.consumeStatusMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Shiru Aniyomi Bridge") },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Hub, contentDescription = null) },
                    label = { Text("Bridge") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Extension, contentDescription = null) },
                    label = { Text("Extensions") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.BugReport, contentDescription = null) },
                    label = { Text("Logs") },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                0 -> BridgeScreen(
                    isRunning = isRunning,
                    activePort = activePort,
                    configuredPort = configuredPort,
                    activeSourceCount = enabledSources.size,
                    extensionCount = extensions.size,
                    serverError = serverError,
                    batteryExempt = batteryExempt,
                    onToggleServer = vm::toggleServer,
                    onUpdatePort = vm::updatePort,
                    onRequestBatteryExemption = vm::requestBatteryExemption,
                    onShowMessage = { msg ->
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                )
                1 -> ExtensionsScreen(
                    extensions = extensions,
                    isScanning = isScanning,
                    customRepos = customRepos,
                    repoEntries = repoEntries,
                    onRescan = vm::rescanExtensions,
                    onToggleExtension = vm::setExtensionEnabled,
                    onUninstallExtension = vm::uninstallExtension,
                    onPickApk = {
                        apkPickerLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                    },
                    onLoadPreferences = vm::loadSourcePreferences,
                    onSaveBooleanPref = vm::saveSourceBoolean,
                    onSaveStringPref = vm::saveSourceString,
                    onSaveStringSetPref = vm::saveSourceStringSet,
                    onAddCustomRepo = vm::addCustomRepo,
                    onRemoveCustomRepo = vm::removeCustomRepo,
                )
                2 -> DiagnosticsScreen(
                    enabledSources = enabledSources,
                    diagnosticState = diagnosticState,
                    logs = logs,
                    onSearch = vm::runTestSearch,
                    onSelectAnime = vm::loadTestEpisodes,
                    onSelectEpisode = vm::loadTestVideos,
                    onClearLogs = vm::clearLogs,
                )
            }
        }
    }
}
