package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.AudioTagInspector
import com.example.audio.ExtendedAudioTags
import com.example.audio.PlaybackUiState
import com.example.audio.ReplayGainPrioritySelector
import com.example.audio.ReplayGainProfile
import com.example.audio.ReplayGainSource
import com.example.audio.SignalPathState
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.data.vault.VaultTrackEntity
import com.example.source.ExternalAudioResolver
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
import com.example.ui.LyricsUiState
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.formatDuration
import com.example.ui.components.formatFileSize
import com.example.ui.components.replayGainProvenancePalette
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import com.example.ui.theme.MonoTimestampStyle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Editorial Full Track Details Bottom Sheet for PureBit Now Playing.
 *
 * Displays untruncated, selectable metadata (ideal for classical movements, multi-artist
 * soundtracks, and archival releases), audiophile codec/resolution telemetry, source/offline
 * state, and lyrics availability — with one-tap copy and direct Signal Path drill-down.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TrackDetailsBottomSheet(
    current: TrackWithDownload,
    playback: PlaybackUiState,
    signalPath: SignalPathState,
    lyricsState: LyricsUiState,
    isInVault: Boolean,
    source: MediaSourceEntity? = null,
    matchedVaultTrack: VaultTrackEntity? = null,
    isAnalyzingReplayGain: Boolean = false,
    onAnalyzeReplayGain: (() -> Unit)? = null,
    onInspectSignalPath: () -> Unit,
    onDismiss: () -> Unit,
    neonPriority: ReplayGainNeonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
) {
    val track = current.track
    val ext = LocalPureBitColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isExternal = ExternalAudioResolver.isTransientExternalTrack(track)
    val isOpenSubsonic = source?.type == SourceType.OPENSUBSONIC ||
        OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)
    val effectiveDurationMs = playback.durationMs.takeIf { it > 0L } ?: track.durationMs

    // Fast on-demand single-file tag enrichment so Composer, Disc #, Release Date,
    // Track/Disc Totals, and Label appear immediately even on previously scanned tracks.
    var liveTags by remember(track.id, current.download?.localFilePath) {
        mutableStateOf(ExtendedAudioTags())
    }
    LaunchedEffect(track.id, current.download?.localFilePath) {
        liveTags = AudioTagInspector.inspectTrack(context, current)
    }

    val effectiveAlbumArtist = track.albumArtist.ifBlank { liveTags.albumArtist }
    val effectiveComposer = track.composer.ifBlank { liveTags.composer }
    val effectiveGenre = track.genre.ifBlank { liveTags.genre }
    val effectiveYear = track.year.takeIf { it > 0 } ?: liveTags.year
    val effectiveReleaseDate = liveTags.releaseDate.ifBlank {
        if (effectiveYear > 0) effectiveYear.toString() else ""
    }
    val effectiveTrackNumber = track.trackNumber.takeIf { it > 0 } ?: liveTags.trackNumber
    val effectiveTrackTotal = liveTags.trackTotal
    val effectiveDiscNumber = when {
        liveTags.discNumber > 0 -> liveTags.discNumber
        track.discNumber > 1 -> track.discNumber
        else -> 0
    }
    val effectiveDiscTotal = liveTags.discTotal
    val effectiveLabel = liveTags.label

    val hasLiveEmbeddedRg = liveTags.replayGainTrackGainDb != null ||
        liveTags.replayGainTrackPeak != null ||
        liveTags.replayGainAlbumGainDb != null ||
        liveTags.replayGainAlbumPeak != null
    val enrichedTrack = remember(track, liveTags) {
        if (!track.hasEmbeddedReplayGain && hasLiveEmbeddedRg) {
            track.copy(
                embeddedRgTrackGainDb = liveTags.replayGainTrackGainDb,
                embeddedRgTrackPeak = liveTags.replayGainTrackPeak,
                embeddedRgAlbumGainDb = liveTags.replayGainAlbumGainDb,
                embeddedRgAlbumPeak = liveTags.replayGainAlbumPeak
            )
        } else {
            track
        }
    }
    val rgSelection = remember(enrichedTrack, matchedVaultTrack, neonPriority) {
        ReplayGainPrioritySelector.select(
            track = enrichedTrack,
            vaultFallback = matchedVaultTrack,
            preferAlbum = false,
            neonPriority = neonPriority
        )
    }
    val fallbackActiveProfile = remember(enrichedTrack, matchedVaultTrack, neonPriority, rgSelection) {
        rgSelection.activeProfile
            ?: enrichedTrack.resolveActiveProfile(
                preferLocalR128ForNeon = neonPriority == ReplayGainNeonPriority.PREFER_LOCAL_R128
            )
            ?: matchedVaultTrack?.takeIf { it.hasReplayGain }?.let { vt ->
                ReplayGainProfile(
                    source = vt.replayGainSourceEnum,
                    trackGainDb = vt.replayGainTrackGainDb,
                    trackPeak = vt.replayGainTrackPeak,
                    albumGainDb = vt.replayGainAlbumGainDb,
                    albumPeak = vt.replayGainAlbumPeak
                )
            }
    }
    val storedRgProfiles = remember(enrichedTrack, rgSelection, fallbackActiveProfile) {
        rgSelection.storedProfiles.ifEmpty {
            enrichedTrack.allStoredReplayGainProfiles().ifEmpty {
                listOfNotNull(fallbackActiveProfile)
            }
        }
    }
    val effectiveRgTrackGain = fallbackActiveProfile?.trackGainDb
    val effectiveRgTrackPeak = fallbackActiveProfile?.trackPeak
    val effectiveRgAlbumGain = fallbackActiveProfile?.albumGainDb
    val effectiveRgAlbumPeak = fallbackActiveProfile?.albumPeak
    val hasEffectiveReplayGain = fallbackActiveProfile != null && (
        effectiveRgTrackGain != null ||
            effectiveRgTrackPeak != null ||
            effectiveRgAlbumGain != null ||
            effectiveRgAlbumPeak != null
        )
    val effectiveRgSource = fallbackActiveProfile?.source ?: ReplayGainSource.NONE
    val rgVaultSynced = isInVault && (
        matchedVaultTrack?.hasReplayGain == true ||
            storedRgProfiles.any { it.source == ReplayGainSource.PUREBIT_R128_ENGINE }
        )

    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    val channelLabel = when (track.channels) {
        1 -> "1.0 Mono"
        2 -> "2.0 Stereo"
        6 -> "5.1 Surround"
        8 -> "7.1 Surround"
        in 3..16 -> "${track.channels}ch Multi-channel"
        else -> "Stereo"
    }

    val resolutionValue = buildString {
        if (track.bitDepth > 0) append("${track.bitDepth}-bit")
        if (track.sampleRateHz > 0) {
            if (isNotEmpty()) append(" / ")
            append(TrackEntity.formatSampleRateKhz(track.sampleRateHz))
        }
        if (isEmpty()) append("Standard PCM")
    }

    val bitrateValue = if (track.bitrateKbps > 0) {
        String.format(Locale.US, "%,d kbps", track.bitrateKbps)
    } else {
        "Variable / Unreported"
    }

    val formatTierLabel = when {
        track.isHiRes -> "${track.codec.uppercase(Locale.US)} · Hi-Res"
        track.isLossless -> "${track.codec.uppercase(Locale.US)} · Lossless"
        else -> track.codec.uppercase(Locale.US)
    }

    val originLabel = resolveTrackOriginLabel(
        track = track,
        source = source,
        isExternal = isExternal
    )

    val deliveryLabel = when {
        playback.playingFromOfflineCache -> "Playing from Offline Cache"
        current.isOfflineReady -> "Downloaded Offline"
        isOpenSubsonic && track.isLossless -> "Streaming Raw Lossless (format=raw)"
        isOpenSubsonic -> "Streaming Original File (format=raw)"
        track.sourceType == TrackOrigin.CLOUD -> "Streaming Over Network"
        else -> "Direct On-Device Read"
    }

    val lyricsLabel = when {
        lyricsState.document != null -> {
            val doc = lyricsState.document
            "${doc.syncMode.badgeLabel} · ${doc.sourceType.label}"
        }
        lyricsState.isLoading -> "Scanning offline sources…"
        else -> "No offline lyrics attached"
    }

    val serverUrlLabel = source?.rootUri
        ?.takeIf { it.isNotBlank() && (isOpenSubsonic || source.type == SourceType.WEBDAV) }
        ?.let { sanitizeTrackDisplayLocation(it) }

    val fileLocationLabel = sanitizeTrackDisplayLocation(
        track.relativePath
            .takeIf { it.isNotBlank() }
            ?: track.streamUri
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .navigationBarsPadding()
                .testTag("track_details_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Eyebrow + Copy Summary Action
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.track_details_eyebrow),
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )

                Surface(
                    onClick = {
                        val summary = buildTrackDetailsSummary(
                            track = track,
                            albumArtist = effectiveAlbumArtist,
                            composer = effectiveComposer,
                            genre = effectiveGenre,
                            releaseDate = effectiveReleaseDate,
                            trackNumber = effectiveTrackNumber,
                            trackTotal = effectiveTrackTotal,
                            discNumber = effectiveDiscNumber,
                            discTotal = effectiveDiscTotal,
                            label = effectiveLabel,
                            durationMs = effectiveDurationMs,
                            resolution = resolutionValue,
                            bitrate = bitrateValue,
                            channels = channelLabel,
                            origin = originLabel,
                            serverUrl = serverUrlLabel,
                            path = fileLocationLabel,
                            rgTrackGain = effectiveRgTrackGain,
                            rgTrackPeak = effectiveRgTrackPeak,
                            rgAlbumGain = effectiveRgAlbumGain,
                            rgAlbumPeak = effectiveRgAlbumPeak,
                            rgSource = effectiveRgSource,
                            rgVaultSynced = rgVaultSynced,
                            storedProfiles = storedRgProfiles,
                            rgSelectionReason = rgSelection.selectionReason
                        )
                        clipboard.setText(AnnotatedString(summary))
                        copied = true
                    },
                    color = if (copied) ext.verifiedEmeraldContainer else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(
                        1.dp,
                        if (copied) ext.verifiedEmerald.copy(alpha = 0.55f) else ext.hairlineBorder
                    ),
                    modifier = Modifier.testTag("track_details_copy_btn")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(R.string.cd_copy_track_details),
                            tint = if (copied) ext.verifiedEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (copied) "Copied" else "Copy Info",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (copied) ext.verifiedEmerald else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Hero Header: Artwork + Full Untruncated Title + Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AlbumArtwork(
                    artworkPath = track.artworkPath,
                    modifier = Modifier.size(68.dp),
                    cornerRadius = 10.dp
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AudioSpecBadge(
                            label = if (track.isHiRes) "HI-RES" else track.codec,
                            isHiRes = track.isHiRes,
                            isLossless = track.isLossless
                        )
                        if (isInVault) {
                            DetailsStatusChip(
                                label = "VAULT",
                                icon = Icons.Filled.BookmarkAdded,
                                containerColor = ext.hiResGoldContainer,
                                contentColor = ext.hiResGold
                            )
                        }
                        if (current.isOfflineReady || playback.playingFromOfflineCache) {
                            DetailsStatusChip(
                                label = "OFFLINE",
                                icon = Icons.Filled.DownloadDone,
                                containerColor = ext.verifiedEmeraldContainer,
                                contentColor = ext.verifiedEmerald
                            )
                        }
                        if (isOpenSubsonic) {
                            DetailsStatusChip(
                                label = "OPENSUBSONIC",
                                icon = Icons.Outlined.Dns,
                                containerColor = ext.hiResGoldContainer,
                                contentColor = ext.hiResGold
                            )
                        }
                        val authenticityBadge = track.forensicsAuthenticityBadge?.trim().orEmpty()
                        if (authenticityBadge.isNotEmpty()) {
                            val isWarning = isTranscodeWarningVerdict(track.forensicsTranscodeVerdict) ||
                                isTranscodeWarningVerdict(authenticityBadge)
                            DetailsStatusChip(
                                label = authenticityBadge.uppercase(Locale.US),
                                icon = if (isWarning) Icons.Outlined.WarningAmber else Icons.Filled.Verified,
                                containerColor = if (isWarning) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    ext.verifiedEmeraldContainer
                                },
                                contentColor = if (isWarning) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    ext.verifiedEmerald
                                }
                            )
                        }
                        val masteringGrade = track.forensicsMasteringGrade?.trim().orEmpty()
                        if (masteringGrade.isNotEmpty()) {
                            val chipLabel = if (masteringGrade.contains("grade", ignoreCase = true)) {
                                masteringGrade.uppercase(Locale.US)
                            } else {
                                "GRADE ${masteringGrade.uppercase(Locale.US)}"
                            }
                            DetailsStatusChip(
                                label = chipLabel,
                                icon = null,
                                containerColor = ext.hiResGoldContainer,
                                contentColor = ext.hiResGold
                            )
                        }
                        if (isExternal) {
                            DetailsStatusChip(
                                label = "EXTERNAL",
                                icon = null,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Section 1: Full Untruncated Metadata & Credits (Selectable)
            DetailsSectionHeader(title = stringResource(R.string.track_details_metadata_section))
            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetadataFieldRow(label = "TITLE", value = track.title)
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(label = "ARTIST", value = track.artist.ifBlank { "Unknown Artist" })
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(label = "ALBUM", value = track.album.ifBlank { "Unknown Album" })

                        if (effectiveAlbumArtist.isNotBlank() &&
                            !effectiveAlbumArtist.equals(track.artist, ignoreCase = true)
                        ) {
                            HorizontalDivider(color = ext.hairlineBorder)
                            MetadataFieldRow(label = "ALBUM ARTIST", value = effectiveAlbumArtist)
                        }

                        if (effectiveComposer.isNotBlank()) {
                            HorizontalDivider(color = ext.hairlineBorder)
                            MetadataFieldRow(label = "COMPOSER", value = effectiveComposer)
                        }

                        if (effectiveGenre.isNotBlank()) {
                            HorizontalDivider(color = ext.hairlineBorder)
                            MetadataFieldRow(label = "GENRE", value = effectiveGenre)
                        }

                        if (effectiveLabel.isNotBlank()) {
                            HorizontalDivider(color = ext.hairlineBorder)
                            MetadataFieldRow(label = "LABEL / PUBLISHER", value = effectiveLabel)
                        }
                    }
                }
            }

            // Section 2: Dedicated Release & Catalog Grid (Year/Date, Duration, Track #, Disc #)
            val catalogTiles = buildList<Pair<String, String>> {
                if (effectiveReleaseDate.isNotBlank()) {
                    val releaseLabel = if (effectiveReleaseDate.length > 4) "RELEASED" else "YEAR"
                    add(releaseLabel to effectiveReleaseDate)
                }
                if (effectiveDurationMs > 0L) {
                    add("DURATION" to formatDuration(effectiveDurationMs))
                }
                if (effectiveTrackNumber > 0) {
                    val trackValue = if (effectiveTrackTotal > 0) {
                        "$effectiveTrackNumber of $effectiveTrackTotal"
                    } else {
                        "$effectiveTrackNumber"
                    }
                    add("TRACK" to trackValue)
                }
                if (effectiveDiscNumber > 0) {
                    val discValue = if (effectiveDiscTotal > 0) {
                        "$effectiveDiscNumber of $effectiveDiscTotal"
                    } else {
                        "$effectiveDiscNumber"
                    }
                    add("DISC" to discValue)
                }
            }

            if (catalogTiles.isNotEmpty()) {
                DetailsSectionHeader(title = stringResource(R.string.track_details_catalog_section))
                SelectionContainer {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("track_details_catalog_grid")
                    ) {
                        catalogTiles.chunked(2).forEach { rowTiles ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowTiles.forEach { (label, value) ->
                                    SpecMetricTile(
                                        label = label,
                                        value = value,
                                        accent = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Section 3: Audiophile Technical Telemetry Grid (3x2 adaptive)
            val specTiles = buildList<Triple<String, String, Color>> {
                val hiResAccent = if (track.isHiRes) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                val defaultAccent = MaterialTheme.colorScheme.onSurface

                add(Triple("FORMAT", formatTierLabel, hiResAccent))
                add(Triple("BITRATE", bitrateValue, defaultAccent))
                if (track.bitDepth > 0) {
                    add(Triple("BIT DEPTH", "${track.bitDepth}-bit", hiResAccent))
                }
                if (track.sampleRateHz > 0) {
                    add(Triple("SAMPLE RATE", TrackEntity.formatSampleRateKhz(track.sampleRateHz), hiResAccent))
                }
                add(Triple("CHANNELS", channelLabel, defaultAccent))
                if (track.fileSizeBytes > 0L) {
                    add(Triple("FILE SIZE", formatFileSize(track.fileSizeBytes), defaultAccent))
                }
            }

            DetailsSectionHeader(title = stringResource(R.string.track_details_specs_section))
            SelectionContainer {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("track_details_specs_grid")
                ) {
                    specTiles.chunked(2).forEach { rowTiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowTiles.forEach { (label, value, accent) ->
                                SpecMetricTile(
                                    label = label,
                                    value = value,
                                    accent = accent,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // Section 3B: Optional Neon Archive Acoustic Forensics (shown only when present)
            if (track.hasNeonForensics) {
                val forensicsTiles = buildList<Triple<String, String, Color>> {
                    val defaultAccent = MaterialTheme.colorScheme.onSurface
                    track.forensicsMasteringGrade?.trim()?.takeIf { it.isNotEmpty() }?.let { grade ->
                        add(Triple("MASTERING GRADE", grade, ext.hiResGold))
                    }
                    track.forensicsQualityBadge?.trim()?.takeIf { it.isNotEmpty() }?.let { qualityBadge ->
                        val badgeAccent = when {
                            isTranscodeWarningVerdict(qualityBadge) -> MaterialTheme.colorScheme.error
                            track.isHiRes ||
                                qualityBadge.contains("hi-res", ignoreCase = true) ||
                                qualityBadge.contains("lossless", ignoreCase = true) ||
                                qualityBadge.contains("atmos", ignoreCase = true) -> ext.hiResGold
                            else -> MaterialTheme.colorScheme.primary
                        }
                        add(Triple("QUALITY BADGE", qualityBadge, badgeAccent))
                    }
                    track.forensicsDrScore?.let { dr ->
                        val drAccent = when {
                            dr >= 10.0 -> ext.verifiedEmerald
                            dr >= 7.0 -> ext.hiResGold
                            else -> MaterialTheme.colorScheme.error
                        }
                        add(Triple("DYNAMIC RANGE", formatDrScore(dr), drAccent))
                    }
                    track.forensicsLufs?.let { lufs ->
                        add(Triple("LOUDNESS", formatLufs(lufs), defaultAccent))
                    }
                    track.forensicsTruePeakDbtp?.let { tp ->
                        val peakAccent = if (tp > 0.0) MaterialTheme.colorScheme.error else defaultAccent
                        add(Triple("TRUE PEAK", formatTruePeakDbtp(tp), peakAccent))
                    }
                    track.forensicsNyquistKhz?.let { nyq ->
                        val nyqAccent = if (nyq >= 22.0) ext.hiResGold else defaultAccent
                        add(Triple("NYQUIST CEILING", formatNyquistKhz(nyq), nyqAccent))
                    }
                    track.forensicsTranscodeVerdict?.trim()?.takeIf { it.isNotEmpty() }?.let { verdict ->
                        val verdictAccent = if (isTranscodeWarningVerdict(verdict)) {
                            MaterialTheme.colorScheme.error
                        } else {
                            ext.verifiedEmerald
                        }
                        add(Triple("TRANSCODE VERDICT", verdict, verdictAccent))
                    }
                    track.forensicsAuthenticityBadge?.trim()?.takeIf { it.isNotEmpty() }?.let { badge ->
                        val badgeAccent = if (isTranscodeWarningVerdict(badge)) {
                            MaterialTheme.colorScheme.error
                        } else {
                            ext.verifiedEmerald
                        }
                        add(Triple("AUTHENTICITY", badge, badgeAccent))
                    }
                }

                if (forensicsTiles.isNotEmpty()) {
                    DetailsSectionHeader(title = stringResource(R.string.track_details_forensics_section))
                    SelectionContainer {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("track_details_forensics_grid")
                        ) {
                            forensicsTiles.chunked(2).forEach { rowTiles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowTiles.forEach { (label, value, accent) ->
                                        SpecMetricTile(
                                            label = label,
                                            value = value,
                                            accent = accent,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 3C: ReplayGain Loudness Telemetry & Provenance Differentiation
            if (hasEffectiveReplayGain || current.isOfflineReady) {
                val replayGainTiles = buildList<Pair<String, String>> {
                    effectiveRgTrackGain?.let { add("TRACK GAIN" to formatGainDb(it)) }
                    effectiveRgTrackPeak?.let { add("TRACK PEAK" to formatPeakLinear(it)) }
                    effectiveRgAlbumGain?.let { add("ALBUM GAIN" to formatGainDb(it)) }
                    effectiveRgAlbumPeak?.let { add("ALBUM PEAK" to formatPeakLinear(it)) }
                }
                val sourcePalette = replayGainProvenancePalette(effectiveRgSource)
                val analyzedDateLabel = track.replayGainAnalyzedAt?.let { epochMs ->
                    runCatching {
                        SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(epochMs))
                    }.getOrNull()
                }
                val sourceSubtitle = when (effectiveRgSource) {
                    ReplayGainSource.PUREBIT_R128_ENGINE -> buildString {
                        append(if (rgVaultSynced) "Saved in Library & My Vault" else "Saved in Library DB")
                        if (!analyzedDateLabel.isNullOrBlank()) append(" · $analyzedDateLabel")
                    }
                    ReplayGainSource.OPENSUBSONIC_SERVER -> if (rgVaultSynced) {
                        "Server Metadata · Synced to Vault"
                    } else {
                        "OpenSubsonic / Neon Archive Metadata"
                    }
                    ReplayGainSource.EMBEDDED_TAG -> if (rgVaultSynced) {
                        "Audio File Header · Synced to Vault"
                    } else {
                        "Read from Audio File Header"
                    }
                    ReplayGainSource.NONE -> "Measure lossless EBU R128 loudness & peak offline"
                }

                DetailsSectionHeader(title = stringResource(R.string.track_details_replaygain_section))
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, sourcePalette.borderColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("track_details_rg_source_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.rg_source_field_label),
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (effectiveRgSource == ReplayGainSource.NONE) {
                                        "Not Analyzed Yet"
                                    } else {
                                        effectiveRgSource.displayLabel
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = sourcePalette.contentColor
                                )
                                if (effectiveRgSource != ReplayGainSource.NONE) {
                                    Surface(
                                        color = sourcePalette.containerColor,
                                        shape = RoundedCornerShape(4.dp),
                                        border = BorderStroke(0.75.dp, sourcePalette.borderColor)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.rg_active_badge),
                                            style = MonoSpecStyle,
                                            color = sourcePalette.contentColor,
                                            modifier = Modifier
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                                .testTag("track_details_rg_active_badge")
                                        )
                                    }
                                }
                            }
                            Text(
                                text = sourceSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (rgSelection.selectionReason.isNotBlank() &&
                                (storedRgProfiles.size > 1 || track.hasNeonForensics)
                            ) {
                                Text(
                                    text = rgSelection.selectionReason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = sourcePalette.contentColor.copy(alpha = 0.9f),
                                    modifier = Modifier.testTag("track_details_rg_selection_reason")
                                )
                            }
                        }
                        if (current.isOfflineReady && onAnalyzeReplayGain != null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                onClick = onAnalyzeReplayGain,
                                enabled = !isAnalyzingReplayGain,
                                color = sourcePalette.containerColor,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, sourcePalette.borderColor),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("track_details_run_r128_btn")
                            ) {
                                Text(
                                    text = if (isAnalyzingReplayGain) {
                                        "Analyzing…"
                                    } else if (hasEffectiveReplayGain) {
                                        stringResource(R.string.rg_reanalyze_inline)
                                    } else {
                                        stringResource(R.string.rg_run_engine_inline)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = sourcePalette.contentColor,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                if (replayGainTiles.isNotEmpty()) {
                    SelectionContainer {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("track_details_replaygain_grid")
                        ) {
                            replayGainTiles.chunked(2).forEach { rowTiles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowTiles.forEach { (label, value) ->
                                        SpecMetricTile(
                                            label = label,
                                            value = value,
                                            accent = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (storedRgProfiles.size >= 2) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("track_details_rg_comparison_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.rg_all_stored_identities),
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            storedRgProfiles.forEach { profile ->
                                val isActiveProfile = profile.source == effectiveRgSource
                                val profilePalette = replayGainProvenancePalette(profile.source)
                                val profileLabel = if (
                                    profile.source == ReplayGainSource.OPENSUBSONIC_SERVER &&
                                    track.hasNeonForensics
                                ) {
                                    stringResource(R.string.rg_neon_archive_identity_label)
                                } else {
                                    profile.source.displayLabel
                                }
                                val metricSummary = buildList {
                                    profile.trackGainDb?.let { add("Track ${formatGainDb(it)}") }
                                    profile.trackPeak?.let { add("Peak ${formatPeakLinear(it)}") }
                                    profile.albumGainDb?.let { add("Album ${formatGainDb(it)}") }
                                    profile.albumPeak?.let { add("Album Peak ${formatPeakLinear(it)}") }
                                }.joinToString(" · ")

                                Surface(
                                    color = if (isActiveProfile) {
                                        profilePalette.containerColor.copy(alpha = 0.55f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isActiveProfile) profilePalette.borderColor else ext.hairlineBorder
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("track_details_rg_identity_${profile.source.name.lowercase()}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = profileLabel,
                                                style = MaterialTheme.typography.labelLarge.copy(
                                                    fontWeight = if (isActiveProfile) FontWeight.SemiBold else FontWeight.Medium
                                                ),
                                                color = if (isActiveProfile) profilePalette.contentColor else MaterialTheme.colorScheme.onSurface
                                            )
                                            if (isActiveProfile) {
                                                Surface(
                                                    color = profilePalette.containerColor,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.75.dp, profilePalette.borderColor)
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.rg_active_badge),
                                                        style = MonoSpecStyle,
                                                        color = profilePalette.contentColor,
                                                        modifier = Modifier
                                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                                            .testTag("track_details_rg_identity_active_${profile.source.name.lowercase()}")
                                                    )
                                                }
                                            }
                                        }
                                        if (metricSummary.isNotEmpty()) {
                                            Text(
                                                text = metricSummary,
                                                style = MonoTimestampStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 4: Source, Playback & File Location
            DetailsSectionHeader(title = stringResource(R.string.track_details_source_section))
            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetadataFieldRow(label = "ORIGIN", value = originLabel)
                        if (!serverUrlLabel.isNullOrBlank()) {
                            HorizontalDivider(color = ext.hairlineBorder)
                            MetadataFieldRow(label = "SERVER URL", value = serverUrlLabel)
                        }
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(label = "DELIVERY", value = deliveryLabel)
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(
                            label = "OUTPUT ROUTE",
                            value = "${signalPath.outputDeviceName} (${signalPath.bitPerfectStatus.label})"
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(label = "LYRICS", value = lyricsLabel)
                        HorizontalDivider(color = ext.hairlineBorder)
                        MetadataFieldRow(
                            label = if (isExternal) "FILE / URI" else "FILE PATH",
                            value = fileLocationLabel
                        )
                    }
                }
            }

            // Direct Link to PureBit's Full 4-Stage Signal Path Inspector
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onInspectSignalPath()
                },
                border = BorderStroke(1.dp, ext.hairlineBorder),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("track_details_signal_path_btn")
            ) {
                Icon(
                    imageVector = Icons.Outlined.GraphicEq,
                    contentDescription = null,
                    tint = ext.hiResGold,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.track_details_inspect_signal_path),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
        }
    }
}

@Composable
private fun DetailsSectionHeader(title: String) {
    Text(
        text = title,
        style = MonoSpecStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
private fun MetadataFieldRow(
    label: String,
    value: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun SpecMetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = accent
            )
        }
    }
}

@Composable
private fun DetailsStatusChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(0.75.dp, contentColor.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(11.dp)
                )
            }
            Text(
                text = label,
                style = MonoSpecStyle,
                color = contentColor
            )
        }
    }
}

internal fun resolveTrackOriginLabel(
    track: TrackEntity,
    source: MediaSourceEntity?,
    isExternal: Boolean
): String = when {
    isExternal -> "External File (Open with PureBit)"
    source?.type == SourceType.OPENSUBSONIC || OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track) -> {
        val serverName = source?.name?.trim().orEmpty()
        if (serverName.isNotEmpty()) "OpenSubsonic Server ($serverName)" else "OpenSubsonic Server"
    }
    source?.type == SourceType.WEBDAV -> {
        val serverName = source.name.trim()
        if (serverName.isNotEmpty()) "WebDAV Cloud ($serverName)" else "WebDAV Cloud Server"
    }
    source?.type == SourceType.DIRECT_URL -> "Direct HTTPS Stream"
    track.sourceType == TrackOrigin.CLOUD -> "Personal Cloud (WebDAV / Stream)"
    else -> "Local Lossless Library"
}

internal fun sanitizeTrackDisplayLocation(rawLocation: String): String {
    val trimmed = rawLocation.trim()
    return if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        OpenSubsonicAuthSigner.redactUrl(trimmed)
    } else {
        trimmed
    }
}

internal fun formatGainDb(gainDb: Double): String {
    val normalized = if (kotlin.math.abs(gainDb) < 0.005) 0.0 else gainDb
    return String.format(Locale.US, "%+.2f dB", normalized)
}

internal fun formatPeakLinear(peak: Double): String {
    val normalized = if (kotlin.math.abs(peak) < 0.00005) 0.0 else peak
    return String.format(Locale.US, "%.4f", normalized)
}

internal fun formatDrScore(drScore: Double): String {
    val rounded = kotlin.math.round(drScore)
    return if (kotlin.math.abs(drScore - rounded) < 0.05) {
        "DR${rounded.toInt()}"
    } else {
        String.format(Locale.US, "DR%.1f", drScore)
    }
}

internal fun formatLufs(lufs: Double): String {
    val normalized = if (kotlin.math.abs(lufs) < 0.05) 0.0 else lufs
    return String.format(Locale.US, "%.1f LUFS", normalized)
}

internal fun formatTruePeakDbtp(truePeakDbtp: Double): String {
    val normalized = if (kotlin.math.abs(truePeakDbtp) < 0.005) 0.0 else truePeakDbtp
    return String.format(Locale.US, "%+.2f dBTP", normalized)
}

internal fun formatNyquistKhz(nyquistKhz: Double): String {
    val hundredths = kotlin.math.round(nyquistKhz * 100.0).toInt()
    return if (hundredths % 10 != 0) {
        String.format(Locale.US, "%.2f kHz", nyquistKhz)
    } else {
        String.format(Locale.US, "%.1f kHz", nyquistKhz)
    }
}

internal fun isTranscodeWarningVerdict(verdict: String?): Boolean {
    val normalized = verdict?.trim()?.lowercase(Locale.US).orEmpty()
    if (normalized.isEmpty()) return false
    val unambiguousWarnings = listOf(
        "lossy",
        "upsampl",
        "fake",
        "suspect",
        "cutoff",
        "fail",
        "invalid",
        "warning",
        "mp3",
        "aac"
    )
    if (unambiguousWarnings.any { normalized.contains(it) }) return true

    val negatedTranscode = listOf("no transcode", "not transcoded", "non-transcoded", "non transcoded")
    if (negatedTranscode.any { normalized.contains(it) }) return false

    return normalized.contains("transcod")
}

internal fun buildTrackDetailsSummary(
    track: TrackEntity,
    albumArtist: String,
    composer: String,
    genre: String,
    releaseDate: String,
    trackNumber: Int,
    trackTotal: Int,
    discNumber: Int,
    discTotal: Int,
    label: String,
    durationMs: Long,
    resolution: String,
    bitrate: String,
    channels: String,
    origin: String,
    serverUrl: String?,
    path: String,
    rgTrackGain: Double? = track.replayGainTrackGainDb,
    rgTrackPeak: Double? = track.replayGainTrackPeak,
    rgAlbumGain: Double? = track.replayGainAlbumGainDb,
    rgAlbumPeak: Double? = track.replayGainAlbumPeak,
    rgSource: ReplayGainSource = ReplayGainSource.inferForTrack(track),
    rgVaultSynced: Boolean = false,
    storedProfiles: List<ReplayGainProfile> = emptyList(),
    rgSelectionReason: String = ""
): String = buildString {
    appendLine("Title: ${track.title}")
    appendLine("Artist: ${track.artist}")
    appendLine("Album: ${track.album}")
    if (albumArtist.isNotBlank() && !albumArtist.equals(track.artist, ignoreCase = true)) {
        appendLine("Album Artist: $albumArtist")
    }
    if (composer.isNotBlank()) appendLine("Composer: $composer")
    if (genre.isNotBlank()) appendLine("Genre: $genre")
    if (label.isNotBlank()) appendLine("Label: $label")
    if (releaseDate.isNotBlank()) appendLine("Release Date: $releaseDate")
    if (trackNumber > 0) {
        appendLine("Track: " + if (trackTotal > 0) "$trackNumber/$trackTotal" else "$trackNumber")
    }
    if (discNumber > 0) {
        appendLine("Disc: " + if (discTotal > 0) "$discNumber/$discTotal" else "$discNumber")
    }
    if (durationMs > 0L) appendLine("Duration: ${formatDuration(durationMs)}")
    appendLine("Format: ${track.codec.uppercase(Locale.US)} · $resolution · $bitrate · $channels")
    if (track.fileSizeBytes > 0L) appendLine("Size: ${formatFileSize(track.fileSizeBytes)}")
    if (track.hasNeonForensics) {
        val parts = buildList {
            track.forensicsMasteringGrade?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Grade $it") }
            track.forensicsQualityBadge?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            track.forensicsDrScore?.let { add(formatDrScore(it)) }
            track.forensicsLufs?.let { add(formatLufs(it)) }
            track.forensicsTruePeakDbtp?.let { add("TP ${formatTruePeakDbtp(it)}") }
            track.forensicsNyquistKhz?.let { add("Nyquist ${formatNyquistKhz(it)}") }
            track.forensicsTranscodeVerdict?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            track.forensicsAuthenticityBadge?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        if (parts.isNotEmpty()) appendLine("Forensics: ${parts.joinToString(" · ")}")
    }
    if (rgTrackGain != null || rgTrackPeak != null || rgAlbumGain != null || rgAlbumPeak != null) {
        val parts = buildList {
            rgTrackGain?.let { add("Track ${formatGainDb(it)}") }
            rgTrackPeak?.let { add("Peak ${formatPeakLinear(it)}") }
            rgAlbumGain?.let { add("Album ${formatGainDb(it)}") }
            rgAlbumPeak?.let { add("Album Peak ${formatPeakLinear(it)}") }
        }
        if (parts.isNotEmpty()) appendLine("ReplayGain: ${parts.joinToString(" · ")}")
        appendLine("ReplayGain Source: ${rgSource.displayLabel} (Vault Synced: ${if (rgVaultSynced) "Yes" else "No"})")
        if (rgSelectionReason.isNotBlank()) {
            appendLine("ReplayGain Priority Rule: $rgSelectionReason")
        }
        if (storedProfiles.size > 1) {
            val profileLines = storedProfiles.map { profile ->
                val labelName = if (profile.source == ReplayGainSource.OPENSUBSONIC_SERVER && track.hasNeonForensics) {
                    "Neon Archive"
                } else {
                    profile.source.shortBadge
                }
                val activeMark = if (profile.source == rgSource) " [ACTIVE]" else ""
                val trackStr = profile.trackGainDb?.let { "Track ${formatGainDb(it)}" }
                val albumStr = profile.albumGainDb?.let { "Album ${formatGainDb(it)}" }
                val vals = listOfNotNull(trackStr, albumStr).joinToString(", ")
                "$labelName$activeMark ($vals)"
            }
            appendLine("ReplayGain Stored Identities: ${profileLines.joinToString(" | ")}")
        }
    }
    appendLine("Source: $origin")
    if (!serverUrl.isNullOrBlank()) appendLine("Server: ${sanitizeTrackDisplayLocation(serverUrl)}")
    append("Path: ${sanitizeTrackDisplayLocation(path)}")
}
