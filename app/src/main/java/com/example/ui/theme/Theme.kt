package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class PureBitExtendedColors(
    val hiResGold: Color = ChampagneGold,
    val hiResGoldContainer: Color = ChampagneGoldContainer,
    val verifiedEmerald: Color = SignalEmerald,
    val verifiedEmeraldContainer: Color = SignalEmeraldContainer,
    val hairlineBorder: Color = HairlineSlate,
    val mutedText: Color = MutedSlate
)

val LocalPureBitColors = staticCompositionLocalOf { PureBitExtendedColors() }

private val EditorialSlateColorScheme = darkColorScheme(
    primary = StudioCobalt,
    onPrimary = GalleryWhite,
    primaryContainer = StudioCobaltContainer,
    onPrimaryContainer = StudioCobaltLight,
    secondary = SilverSlate,
    onSecondary = ObsidianSlate,
    secondaryContainer = ElevatedSlate,
    onSecondaryContainer = GalleryWhite,
    tertiary = ChampagneGold,
    onTertiary = ObsidianSlate,
    tertiaryContainer = ChampagneGoldContainer,
    onTertiaryContainer = ChampagneGold,
    background = ObsidianSlate,
    onBackground = GalleryWhite,
    surface = ArchitecturalSlate,
    onSurface = GalleryWhite,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = SilverSlate,
    surfaceContainerLowest = ObsidianSlate,
    surfaceContainerLow = ArchitecturalSlate,
    surfaceContainer = ElevatedSlate,
    surfaceContainerHigh = SurfaceHighlight,
    outline = HairlineSlate,
    outlineVariant = HairlineSlate,
    error = StudioCrimson,
    onError = GalleryWhite,
    errorContainer = StudioCrimsonContainer,
    onErrorContainer = StudioCrimson
)

@Composable
fun PureBitTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalPureBitColors provides PureBitExtendedColors()
    ) {
        MaterialTheme(
            colorScheme = EditorialSlateColorScheme,
            typography = Typography,
            content = content
        )
    }
}
