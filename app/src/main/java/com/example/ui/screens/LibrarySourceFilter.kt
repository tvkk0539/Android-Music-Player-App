package com.example.ui.screens

import com.example.data.local.AlbumSummary
import com.example.data.local.ArtistSummary
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload

/**
 * Unified Library source filter allowing 1-tap scoping across All Sources, Local on-device
 * folders, or any connected OpenSubsonic / WebDAV / Direct HTTPS server without consuming
 * an extra bottom navigation tab.
 */
sealed interface LibrarySourceFilter {
    data object AllSources : LibrarySourceFilter
    data object LocalOnly : LibrarySourceFilter
    data class SpecificSource(
        val sourceId: String,
        val label: String,
        val sourceType: String
    ) : LibrarySourceFilter
}

/**
 * Builds the visible 1-tap source filter chips for the Library screen.
 * Returns an empty list when only 0–1 local-only source exists so single-folder libraries
 * stay uncluttered.
 */
fun buildLibrarySourceFilterOptions(sources: List<MediaSourceEntity>): List<LibrarySourceFilter> {
    if (sources.isEmpty()) return emptyList()
    val localSources = sources.filter { it.type == SourceType.LOCAL_FOLDER }
    val remoteSources = sources
        .filter { it.type != SourceType.LOCAL_FOLDER }
        .sortedWith(
            compareBy<MediaSourceEntity>(
                { sourceTypeSortOrder(it.type) },
                { it.name.lowercase() }
            )
        )

    if (remoteSources.isEmpty() && localSources.size <= 1) {
        return emptyList()
    }

    return buildList {
        add(LibrarySourceFilter.AllSources)
        if (remoteSources.isNotEmpty()) {
            if (localSources.isNotEmpty()) {
                add(LibrarySourceFilter.LocalOnly)
            }
            remoteSources.forEach { source ->
                add(
                    LibrarySourceFilter.SpecificSource(
                        sourceId = source.id,
                        label = source.name.ifBlank { defaultLabelForSourceType(source.type) },
                        sourceType = source.type
                    )
                )
            }
        } else {
            localSources
                .sortedBy { it.name.lowercase() }
                .forEach { source ->
                    add(
                        LibrarySourceFilter.SpecificSource(
                            sourceId = source.id,
                            label = source.name.ifBlank { "Local Folder" },
                            sourceType = source.type
                        )
                    )
                }
        }
    }
}

/**
 * Returns true if [current] is still present in [options] (or is [LibrarySourceFilter.AllSources]).
 */
fun isSourceFilterStillValid(
    current: LibrarySourceFilter,
    options: List<LibrarySourceFilter>
): Boolean {
    if (current == LibrarySourceFilter.AllSources) return true
    return when (current) {
        LibrarySourceFilter.LocalOnly -> options.any { it == LibrarySourceFilter.LocalOnly }
        is LibrarySourceFilter.SpecificSource -> options.any {
            it is LibrarySourceFilter.SpecificSource && it.sourceId == current.sourceId
        }
        LibrarySourceFilter.AllSources -> true
    }
}

/**
 * Filters a list of [TrackWithDownload] according to [filter].
 */
fun filterTracksBySource(
    tracks: List<TrackWithDownload>,
    filter: LibrarySourceFilter
): List<TrackWithDownload> = when (filter) {
    LibrarySourceFilter.AllSources -> tracks
    LibrarySourceFilter.LocalOnly -> tracks.filter { it.track.sourceType == TrackOrigin.LOCAL }
    is LibrarySourceFilter.SpecificSource -> tracks.filter { it.track.sourceId == filter.sourceId }
}

/**
 * Derives sorted [AlbumSummary] entries from a source-scoped track list.
 */
fun deriveAlbumsFromTracks(tracks: List<TrackWithDownload>): List<AlbumSummary> {
    if (tracks.isEmpty()) return emptyList()
    return tracks
        .groupBy { it.track.album.ifBlank { "Single / Unknown Album" } }
        .map { (albumName, items) ->
            val sortedItems = items.sortedWith(
                compareBy({ it.track.discNumber }, { it.track.trackNumber }, { it.track.title.lowercase() })
            )
            val representative = sortedItems.firstOrNull { it.track.isHiRes }
                ?: sortedItems.firstOrNull { it.track.isLossless }
                ?: sortedItems.first()
            val primaryArtist = sortedItems
                .firstOrNull { it.track.albumArtist.isNotBlank() }?.track?.albumArtist
                ?: sortedItems.first().track.artist.ifBlank { "Unknown Artist" }
            AlbumSummary(
                album = albumName,
                artist = primaryArtist,
                artworkPath = sortedItems.firstNotNullOfOrNull { it.track.artworkPath?.takeIf(String::isNotBlank) },
                trackCount = sortedItems.size,
                maxBitDepth = sortedItems.maxOf { it.track.bitDepth },
                maxSampleRateHz = sortedItems.maxOf { it.track.sampleRateHz },
                isHiRes = sortedItems.any { it.track.isHiRes },
                isLossless = sortedItems.any { it.track.isLossless },
                codec = representative.track.codec
            )
        }
        .sortedBy { it.album.lowercase() }
}

/**
 * Derives sorted [ArtistSummary] entries from a source-scoped track list.
 */
fun deriveArtistsFromTracks(tracks: List<TrackWithDownload>): List<ArtistSummary> {
    if (tracks.isEmpty()) return emptyList()
    return tracks
        .groupBy { it.track.artist.ifBlank { "Unknown Artist" } }
        .map { (artistName, items) ->
            val distinctAlbums = items
                .map { it.track.album.ifBlank { "Single / Unknown Album" } }
                .distinct()
                .size
            ArtistSummary(
                artist = artistName,
                trackCount = items.size,
                albumCount = distinctAlbums,
                artworkPath = items.firstNotNullOfOrNull { it.track.artworkPath?.takeIf(String::isNotBlank) }
            )
        }
        .sortedBy { it.artist.lowercase() }
}

private fun sourceTypeSortOrder(type: String): Int = when (type) {
    SourceType.OPENSUBSONIC -> 0
    SourceType.WEBDAV -> 1
    SourceType.DIRECT_URL -> 2
    else -> 3
}

private fun defaultLabelForSourceType(type: String): String = when (type) {
    SourceType.OPENSUBSONIC -> "OpenSubsonic"
    SourceType.WEBDAV -> "WebDAV"
    SourceType.DIRECT_URL -> "Direct Stream"
    else -> "Local Folder"
}
