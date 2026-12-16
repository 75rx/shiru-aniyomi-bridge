package com.shiru.aniyomibridge.runtime

import android.graphics.drawable.Drawable
import eu.kanade.tachiyomi.animesource.AnimeSource
import kotlinx.serialization.Serializable

data class LoadedAnimeSource(
    val id: Long,
    val name: String,
    val lang: String,
    val supportsLatest: Boolean,
    val baseUrl: String,
    val pkgName: String,
    val isConfigurable: Boolean,
    val source: AnimeSource,
)

data class DiscoveredExtension(
    val pkgName: String,
    val name: String,
    val versionName: String,
    val versionCode: Long,
    val libVersion: Double,
    val lang: String,
    val isNsfw: Boolean,
    val icon: Drawable?,
    val isEnabled: Boolean,
    val errorMessage: String? = null,
    val sources: List<LoadedAnimeSource> = emptyList(),
)

sealed interface SourcePreferenceItem {
    val key: String
    val title: String
    val summary: String?

    data class SwitchPref(
        override val key: String,
        override val title: String,
        override val summary: String?,
        val value: Boolean,
    ) : SourcePreferenceItem

    data class TextPref(
        override val key: String,
        override val title: String,
        override val summary: String?,
        val value: String,
    ) : SourcePreferenceItem

    data class ListPref(
        override val key: String,
        override val title: String,
        override val summary: String?,
        val entries: List<String>,
        val entryValues: List<String>,
        val value: String,
    ) : SourcePreferenceItem

    data class MultiSelectPref(
        override val key: String,
        override val title: String,
        override val summary: String?,
        val entries: List<String>,
        val entryValues: List<String>,
        val values: Set<String>,
    ) : SourcePreferenceItem
}

@Serializable
data class NormalizedSourceDto(
    val id: String,
    val name: String,
    val lang: String,
    val supportsLatest: Boolean,
    val baseUrl: String,
    val pkgName: String,
    val isNsfw: Boolean,
)

@Serializable
data class NormalizedAnimeDto(
    val sourceId: String,
    val sourceName: String,
    val lang: String,
    val title: String,
    val url: String,
    val thumbnailUrl: String? = null,
    val author: String? = null,
    val genre: String? = null,
    val status: Int = 0,
    val description: String? = null,
)

@Serializable
data class NormalizedEpisodeDto(
    val sourceId: String,
    val name: String,
    val url: String,
    val episodeNumber: Float,
    val dateUpload: Long,
    val scanlator: String? = null,
    val fillermark: Boolean = false,
)

@Serializable
data class NormalizedTrackDto(
    val url: String,
    val lang: String,
)

@Serializable
data class NormalizedVideoDto(
    val sourceId: String,
    val quality: String,
    val videoTitle: String,
    val videoUrl: String,
    val proxyUrl: String,
    val resolution: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitleTracks: List<NormalizedTrackDto> = emptyList(),
    val audioTracks: List<NormalizedTrackDto> = emptyList(),
)
