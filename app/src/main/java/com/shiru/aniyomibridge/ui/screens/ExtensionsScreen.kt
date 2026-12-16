package com.shiru.aniyomibridge.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shiru.aniyomibridge.runtime.DiscoveredExtension
import com.shiru.aniyomibridge.runtime.LoadedAnimeSource
import com.shiru.aniyomibridge.runtime.SourcePreferenceItem
import com.shiru.aniyomibridge.ui.CustomRepoExtensionEntry

@Composable
fun ExtensionsScreen(
    extensions: List<DiscoveredExtension>,
    isScanning: Boolean,
    customRepos: List<String>,
    repoEntries: Map<String, List<CustomRepoExtensionEntry>>,
    onRescan: () -> Unit,
    onToggleExtension: (String, Boolean) -> Unit,
    onUninstallExtension: (String) -> Unit,
    onPickApk: () -> Unit,
    onLoadPreferences: (Long) -> List<SourcePreferenceItem>,
    onSaveBooleanPref: (Long, String, Boolean) -> Unit,
    onSaveStringPref: (Long, String, String) -> Unit,
    onSaveStringSetPref: (Long, String, Set<String>) -> Unit,
    onAddCustomRepo: (String) -> Unit,
    onRemoveCustomRepo: (String) -> Unit,
) {
    var editingSource by remember { mutableStateOf<LoadedAnimeSource?>(null) }
    var activePrefs by remember { mutableStateOf<List<SourcePreferenceItem>>(emptyList()) }
    var showRepoDialog by remember { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = onPickApk) {
                Icon(Icons.Default.Add, contentDescription = "Install local APK")
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Installed Anime Extensions (${extensions.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { showRepoDialog = true }) {
                            Text("Custom Repos (${customRepos.size})")
                        }
                        Spacer(Modifier.width(4.dp))
                        IconButton(onClick = onRescan, enabled = !isScanning) {
                            if (isScanning) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Rescan extensions")
                            }
                        }
                    }
                }
            }

            if (extensions.isEmpty() && !isScanning) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "No Aniyomi Anime Extensions Found",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "This bridge only loads Aniyomi anime extension APKs (Mihon/Tachiyomi manga extensions are excluded). Install an anime extension APK or tap + to pick a local .apk file. No repositories are preloaded.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            items(extensions, key = { it.pkgName }) { ext ->
                ExtensionCard(
                    extension = ext,
                    onToggle = { enabled -> onToggleExtension(ext.pkgName, enabled) },
                    onUninstall = { onUninstallExtension(ext.pkgName) },
                    onOpenSettings = { source ->
                        activePrefs = onLoadPreferences(source.id)
                        editingSource = source
                    },
                )
            }
        }
    }

    editingSource?.let { source ->
        SourcePreferencesDialog(
            source = source,
            initialItems = activePrefs,
            onDismiss = { editingSource = null },
            onSaveBoolean = { k, v -> onSaveBooleanPref(source.id, k, v) },
            onSaveString = { k, v -> onSaveStringPref(source.id, k, v) },
            onSaveStringSet = { k, v -> onSaveStringSetPref(source.id, k, v) },
        )
    }

    if (showRepoDialog) {
        CustomReposDialog(
            repos = customRepos,
            repoEntries = repoEntries,
            onAddRepo = onAddCustomRepo,
            onRemoveRepo = onRemoveCustomRepo,
            onDismiss = { showRepoDialog = false },
        )
    }
}

@Composable
private fun ExtensionCard(
    extension: DiscoveredExtension,
    onToggle: (Boolean) -> Unit,
    onUninstall: () -> Unit,
    onOpenSettings: (LoadedAnimeSource) -> Unit,
) {
    val iconBitmap = remember(extension.pkgName, extension.icon) {
        extension.icon?.let { drawableToBitmap(it).asImageBitmap() }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = extension.name,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Extension, contentDescription = null)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = extension.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${extension.pkgName} • v${extension.versionName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Switch(
                    checked = extension.isEnabled,
                    onCheckedChange = onToggle,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (extension.lang.isNotBlank()) {
                    AssistChip(onClick = {}, label = { Text(extension.lang.uppercase()) })
                }
                if (extension.isNsfw) {
                    AssistChip(onClick = {}, label = { Text("18+") })
                }
                AssistChip(
                    onClick = {},
                    label = { Text("lib v${extension.libVersion.toInt()}") },
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onUninstall) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Uninstall extension",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (!extension.errorMessage.isNullOrBlank()) {
                Text(
                    text = extension.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (extension.sources.isNotEmpty()) {
                HorizontalDivider()
                extension.sources.forEach { src ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${src.name} (${src.lang})",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "ID: ${src.id}${if (src.baseUrl.isNotBlank()) " • ${src.baseUrl}" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (src.isConfigurable) {
                            IconButton(onClick = { onOpenSettings(src) }) {
                                Icon(Icons.Default.Settings, contentDescription = "Source settings")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourcePreferencesDialog(
    source: LoadedAnimeSource,
    initialItems: List<SourcePreferenceItem>,
    onDismiss: () -> Unit,
    onSaveBoolean: (String, Boolean) -> Unit,
    onSaveString: (String, String) -> Unit,
    onSaveStringSet: (String, Set<String>) -> Unit,
) {
    val items = remember(initialItems) {
        mutableStateListOf<SourcePreferenceItem>().apply { addAll(initialItems) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${source.name} Settings") },
        text = {
            if (items.isEmpty()) {
                Text("This source exposes no configurable preferences.")
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items.forEachIndexed { idx, pref ->
                        when (pref) {
                            is SourcePreferenceItem.SwitchPref -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(pref.title, style = MaterialTheme.typography.bodyMedium)
                                        if (!pref.summary.isNullOrBlank()) {
                                            Text(
                                                pref.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = pref.value,
                                        onCheckedChange = { checked ->
                                            items[idx] = pref.copy(value = checked)
                                            onSaveBoolean(pref.key, checked)
                                        },
                                    )
                                }
                            }
                            is SourcePreferenceItem.TextPref -> {
                                OutlinedTextField(
                                    value = pref.value,
                                    onValueChange = { updated ->
                                        items[idx] = pref.copy(value = updated)
                                        onSaveString(pref.key, updated)
                                    },
                                    label = { Text(pref.title) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is SourcePreferenceItem.ListPref -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        pref.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    pref.entries.forEachIndexed { eIdx, label ->
                                        val entryVal = pref.entryValues.getOrNull(eIdx) ?: label
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(
                                                selected = pref.value == entryVal,
                                                onClick = {
                                                    items[idx] = pref.copy(value = entryVal)
                                                    onSaveString(pref.key, entryVal)
                                                },
                                            )
                                            Text(label, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            is SourcePreferenceItem.MultiSelectPref -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        pref.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    pref.entries.forEachIndexed { eIdx, label ->
                                        val entryVal = pref.entryValues.getOrNull(eIdx) ?: label
                                        val checked = entryVal in pref.values
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = { isChecked ->
                                                    val next = if (isChecked) pref.values + entryVal else pref.values - entryVal
                                                    items[idx] = pref.copy(values = next)
                                                    onSaveStringSet(pref.key, next)
                                                },
                                            )
                                            Text(label, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                        if (idx < items.lastIndex) HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

@Composable
private fun CustomReposDialog(
    repos: List<String>,
    repoEntries: Map<String, List<CustomRepoExtensionEntry>>,
    onAddRepo: (String) -> Unit,
    onRemoveRepo: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var inputUrl by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom Repository URLs") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Add your own custom JSON repository URL manually. No URLs are bundled or preloaded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = inputUrl,
                    onValueChange = { inputUrl = it },
                    label = { Text("https://.../index.min.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        if (inputUrl.isNotBlank()) {
                            onAddRepo(inputUrl)
                            inputUrl = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Add Repository")
                }

                if (repos.isEmpty()) {
                    Text(
                        text = "No custom repositories added.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    repos.forEach { repo ->
                        val count = repoEntries[repo]?.size
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(repo, style = MaterialTheme.typography.bodySmall)
                                if (count != null) {
                                    Text(
                                        "$count extension entries fetched",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            IconButton(onClick = { onRemoveRepo(repo) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove repo")
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

private fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val w = drawable.intrinsicWidth.coerceAtLeast(1)
    val h = drawable.intrinsicHeight.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap
}
