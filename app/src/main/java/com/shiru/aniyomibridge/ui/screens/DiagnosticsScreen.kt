package com.shiru.aniyomibridge.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shiru.aniyomibridge.runtime.BridgeLogEntry
import com.shiru.aniyomibridge.runtime.LoadedAnimeSource
import com.shiru.aniyomibridge.runtime.LogLevel
import com.shiru.aniyomibridge.runtime.NormalizedAnimeDto
import com.shiru.aniyomibridge.runtime.NormalizedEpisodeDto
import com.shiru.aniyomibridge.ui.DiagnosticTestState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    enabledSources: List<LoadedAnimeSource>,
    diagnosticState: DiagnosticTestState,
    logs: List<BridgeLogEntry>,
    onSearch: (String, Long?) -> Unit,
    onSelectAnime: (NormalizedAnimeDto) -> Unit,
    onSelectEpisode: (NormalizedEpisodeDto) -> Unit,
    onClearLogs: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedSource by remember { mutableStateOf<LoadedAnimeSource?>(null) }
    var sourceMenuExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Built-In Extension Test Search",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ExposedDropdownMenuBox(
                        expanded = sourceMenuExpanded,
                        onExpandedChange = { sourceMenuExpanded = !sourceMenuExpanded },
                    ) {
                        OutlinedTextField(
                            value = selectedSource?.let { "${it.name} (${it.lang})" } ?: "All Enabled Sources (${enabledSources.size})",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Target Source") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sourceMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = sourceMenuExpanded,
                            onDismissRequest = { sourceMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("All Enabled Sources (${enabledSources.size})") },
                                onClick = {
                                    selectedSource = null
                                    sourceMenuExpanded = false
                                },
                            )
                            enabledSources.forEach { src ->
                                DropdownMenuItem(
                                    text = { Text("${src.name} (${src.lang})") },
                                    onClick = {
                                        selectedSource = src
                                        sourceMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text("Anime query") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onSearch(query, selectedSource?.id) },
                            enabled = !diagnosticState.isSearching && enabledSources.isNotEmpty(),
                            modifier = Modifier.height(52.dp),
                        ) {
                            if (diagnosticState.isSearching) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Search, contentDescription = "Search")
                            }
                        }
                    }

                    if (!diagnosticState.error.isNullOrBlank()) {
                        Text(
                            text = diagnosticState.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    if (diagnosticState.animeResults.isNotEmpty()) {
                        Text(
                            text = "Results (${diagnosticState.animeResults.size}) — tap to load episodes:",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        diagnosticState.animeResults.take(8).forEach { anime ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectAnime(anime) },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(anime.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${anime.sourceName} • ${anime.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (diagnosticState.isLoadingEpisodes) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Loading episodes...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (diagnosticState.episodes.isNotEmpty()) {
                        Text(
                            text = "Episodes for ${diagnosticState.selectedAnime?.title} (${diagnosticState.episodes.size}) — tap to resolve streams:",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        diagnosticState.episodes.take(6).forEach { ep ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectEpisode(ep) },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(ep.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                    Text(
                                        "Ep ${ep.episodeNumber} • ${ep.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (diagnosticState.isLoadingVideos) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Resolving video streams...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (diagnosticState.videos.isNotEmpty()) {
                        Text(
                            text = "Resolved Streams (${diagnosticState.videos.size}):",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        diagnosticState.videos.forEach { vid ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(vid.quality, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Direct: ${vid.videoUrl}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Proxy: ${vid.proxyUrl}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live Logs (${logs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onClearLogs) {
                    Icon(Icons.Default.ClearAll, contentDescription = "Clear logs")
                }
            }
        }

        if (logs.isEmpty()) {
            item {
                Text(
                    text = "No log entries yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(logs.asReversed(), key = { it.id }) { entry ->
                val levelColor = when (entry.level) {
                    LogLevel.ERROR -> MaterialTheme.colorScheme.error
                    LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                    LogLevel.HTTP -> MaterialTheme.colorScheme.primary
                    LogLevel.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = entry.timestamp,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "[${entry.level}]",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = levelColor,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = entry.tag,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        text = entry.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider()
                }
            }
        }
    }
}
