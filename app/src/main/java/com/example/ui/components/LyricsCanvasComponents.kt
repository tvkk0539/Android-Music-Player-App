package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.PlaybackUiState
import com.example.lyrics.LyricsDocument
import com.example.lyrics.LyricsLine
import com.example.lyrics.LyricsLineAlignment
import com.example.lyrics.LyricsSyllable
import com.example.lyrics.LyricsSyncMode
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.PureBitSansFont
import kotlinx.coroutines.launch

enum class LyricsViewportStyle {
    INLINE,
    CINEMA
}

/**
 * Pure-Kotlin timing helpers shared across 60fps UI rendering and unit tests.
 */
object LyricsSyncEngine {
    const val INSTRUMENTAL_GAP_THRESHOLD_MS = 5_000L
    const val INTRO_GAP_THRESHOLD_MS = 4_000L

    /**
     * Returns the index of the active lyric line at [positionMs], or `-1` if before the first
     * line or inside an extended instrumental break (`>= 5s`).
     */
    fun findActiveLineIndex(lines: List<LyricsLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        if (positionMs < lines.first().startMs) return -1

        // Binary search for the last line whose startMs <= positionMs
        var lo = 0
        var hi = lines.lastIndex
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startMs <= positionMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return -1

        val line = lines[candidate]
        val next = lines.getOrNull(candidate + 1)
        if (next != null && line.endMs > line.startMs) {
            val gapDuration = next.startMs - line.endMs
            if (gapDuration >= INSTRUMENTAL_GAP_THRESHOLD_MS &&
                positionMs > line.endMs + 450L &&
                positionMs < next.startMs - 250L
            ) {
                return -1
            }
        }
        return candidate
    }

    /**
     * Returns normalized `0f..1f` progress through a long intro or inter-line instrumental break,
     * or `null` when vocals are active or the gap is shorter than the threshold.
     */
    fun computeInstrumentalBreakProgress(lines: List<LyricsLine>, positionMs: Long): Float? {
        if (lines.isEmpty()) return null

        // Long intro before the first sung line
        val firstStart = lines.first().startMs
        if (firstStart >= INTRO_GAP_THRESHOLD_MS && positionMs in 0L until (firstStart - 250L)) {
            return (positionMs.toFloat() / firstStart.toFloat()).coerceIn(0f, 1f)
        }

        // Extended gap between adjacent lines
        for (i in 0 until lines.lastIndex) {
            val cur = lines[i]
            val next = lines[i + 1]
            if (cur.endMs <= cur.startMs) continue
            val gap = next.startMs - cur.endMs
            if (gap >= INSTRUMENTAL_GAP_THRESHOLD_MS &&
                positionMs > cur.endMs + 450L &&
                positionMs < next.startMs - 250L
            ) {
                return ((positionMs - cur.endMs).toFloat() / gap.toFloat()).coerceIn(0f, 1f)
            }
        }
        return null
    }

    /**
     * Returns the index that auto-scroll should keep centered even during an instrumental break
     * (anchors to the upcoming line so the listener sees what's coming next).
     */
    fun findScrollTargetIndex(lines: List<LyricsLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return 0
        val active = findActiveLineIndex(lines, positionMs)
        if (active >= 0) return active
        val nextUpcoming = lines.indexOfFirst { it.startMs > positionMs }
        return if (nextUpcoming >= 0) nextUpcoming else lines.lastIndex
    }

    /**
     * Builds a smooth liquid-gold sweep [AnnotatedString] across syllable/word timings.
     * Completed syllables shine in [sungColor]; the currently vocalized syllable sweeps
     * smoothly across its characters with a glowing [accentColor] leading edge.
     */
    fun buildSyllableSweepText(
        syllables: List<LyricsSyllable>,
        positionMs: Long,
        sungColor: Color,
        accentColor: Color,
        upcomingColor: Color
    ): AnnotatedString = buildAnnotatedString {
        for (syl in syllables) {
            val text = syl.text
            if (text.isEmpty()) continue
            when {
                positionMs >= syl.endMs -> {
                    withStyle(SpanStyle(color = sungColor)) {
                        append(text)
                    }
                }

                positionMs <= syl.startMs -> {
                    withStyle(SpanStyle(color = upcomingColor)) {
                        append(text)
                    }
                }

                else -> {
                    val dur = (syl.endMs - syl.startMs).coerceAtLeast(1L).toFloat()
                    val progress = ((positionMs - syl.startMs).toFloat() / dur).coerceIn(0f, 1f)
                    val len = text.length
                    if (len == 1) {
                        val c = if (progress < 0.55f) {
                            lerp(upcomingColor, accentColor, (progress / 0.55f).coerceIn(0f, 1f))
                        } else {
                            lerp(accentColor, sungColor, ((progress - 0.55f) / 0.45f).coerceIn(0f, 1f))
                        }
                        withStyle(SpanStyle(color = c)) { append(text) }
                    } else {
                        // Sweep across characters with a 1.6-char liquid-gold leading wave
                        val sweepPos = progress * (len + 0.8f)
                        for (idx in 0 until len) {
                            val dist = sweepPos - idx.toFloat()
                            val charColor = when {
                                dist >= 1.55f -> sungColor
                                dist >= 0.75f -> lerp(
                                    accentColor,
                                    sungColor,
                                    ((dist - 0.75f) / 0.8f).coerceIn(0f, 1f)
                                )
                                dist > 0f -> lerp(
                                    upcomingColor,
                                    accentColor,
                                    (dist / 0.75f).coerceIn(0f, 1f)
                                )
                                else -> upcomingColor
                            }
                            withStyle(SpanStyle(color = charColor)) {
                                append(text[idx])
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 60fps local clock interpolator anchored to Media3's latest position snapshot.
 * Runs `withFrameNanos` strictly while [active] and playing, with zero Media3 IPC overhead.
 */
@Composable
fun rememberInterpolatedLyricsPositionMs(
    playback: PlaybackUiState,
    active: Boolean
): State<Long> {
    val trackId = playback.currentTrack?.track?.id
    val displayPos = remember(trackId) { mutableLongStateOf(playback.positionMs) }

    // Anchor state updated whenever Media3 publishes a new position or playback state changes
    var anchorPosMs by remember(trackId) { mutableLongStateOf(playback.positionMs) }
    var anchorRealtimeMs by remember(trackId) { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(trackId, playback.positionMs, playback.isPlaying, playback.isBuffering) {
        val now = SystemClock.elapsedRealtime()
        val projected = if (playback.isPlaying && !playback.isBuffering) {
            anchorPosMs + (now - anchorRealtimeMs)
        } else {
            anchorPosMs
        }
        val drift = kotlin.math.abs(playback.positionMs - projected)
        // Re-anchor cleanly on seek, pause, buffer, or meaningful drift (>160ms)
        if (!playback.isPlaying || playback.isBuffering || drift > 160L || playback.positionMs < anchorPosMs) {
            anchorPosMs = playback.positionMs
            anchorRealtimeMs = now
            displayPos.longValue = playback.positionMs
        } else {
            // Soft phase lock without visual jitter
            anchorPosMs = playback.positionMs
            anchorRealtimeMs = now
        }
    }

    LaunchedEffect(active, trackId, playback.isPlaying, playback.isBuffering, playback.durationMs) {
        if (!active || !playback.isPlaying || playback.isBuffering) {
            displayPos.longValue = playback.positionMs
            return@LaunchedEffect
        }
        val maxDuration = playback.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        while (true) {
            withFrameNanos {
                val elapsed = (SystemClock.elapsedRealtime() - anchorRealtimeMs).coerceAtLeast(0L)
                displayPos.longValue = (anchorPosMs + elapsed).coerceIn(0L, maxDuration)
            }
        }
    }

    return displayPos
}

/**
 * Reusable 60fps synced/syllable/plain lyrics viewport powering both the Inline Live Lyrics Card
 * (Phase 2) and the Full-Screen Cinema Lyrics Overlay (Phase 3).
 */
@Composable
fun SyncedLyricsViewport(
    document: LyricsDocument,
    playback: PlaybackUiState,
    style: LyricsViewportStyle,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    topContentPadding: androidx.compose.ui.unit.Dp = 36.dp,
    bottomContentPadding: androidx.compose.ui.unit.Dp = 44.dp
) {
    val ext = LocalPureBitColors.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var viewportHeightPx by remember { mutableStateOf(0) }
    var isManualScrollLocked by remember(document) { mutableStateOf(false) }

    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(isDragged) {
        if (isDragged && document.isSynced) {
            isManualScrollLocked = true
        }
    }

    val livePositionMs by rememberInterpolatedLyricsPositionMs(
        playback = playback,
        active = document.isSynced
    )

    val activeLineIndex by remember(document) {
        derivedStateOf {
            if (!document.isSynced) -1
            else LyricsSyncEngine.findActiveLineIndex(document.lines, livePositionMs)
        }
    }

    val scrollTargetIndex by remember(document) {
        derivedStateOf {
            if (!document.isSynced) 0
            else LyricsSyncEngine.findScrollTargetIndex(document.lines, livePositionMs)
        }
    }

    val instrumentalProgress by remember(document) {
        derivedStateOf {
            if (!document.isSynced) null
            else LyricsSyncEngine.computeInstrumentalBreakProgress(document.lines, livePositionMs)
        }
    }

    // Smooth auto-scroll whenever active/upcoming line changes and user hasn't scrolled away
    LaunchedEffect(scrollTargetIndex, isManualScrollLocked, document, viewportHeightPx) {
        if (!document.isSynced || isManualScrollLocked || document.lines.isEmpty()) return@LaunchedEffect
        val targetOffset = if (viewportHeightPx > 0) {
            -(viewportHeightPx * if (style == LyricsViewportStyle.CINEMA) 0.30f else 0.24f).toInt()
        } else 0
        runCatching {
            listState.animateScrollToItem(
                index = scrollTargetIndex.coerceIn(0, document.lines.lastIndex),
                scrollOffset = targetOffset
            )
        }
    }

    val primaryTextSize = if (style == LyricsViewportStyle.CINEMA) 27.sp else 19.sp
    val primaryLineHeight = if (style == LyricsViewportStyle.CINEMA) 35.sp else 25.sp
    val bgVocalTextSize = if (style == LyricsViewportStyle.CINEMA) 16.sp else 13.sp
    val bgVocalLineHeight = if (style == LyricsViewportStyle.CINEMA) 22.sp else 18.sp
    val verticalGap = if (style == LyricsViewportStyle.CINEMA) 20.dp else 13.dp
    val horizontalPad = if (style == LyricsViewportStyle.CINEMA) 26.dp else 16.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportHeightPx = it.height }
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = topContentPadding,
                bottom = bottomContentPadding,
                start = horizontalPad,
                end = horizontalPad
            ),
            verticalArrangement = Arrangement.spacedBy(verticalGap),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    // Soft editorial top & bottom alpha vignette so scrolling lines dissolve cleanly
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.12f to Color.Black,
                            0.86f to Color.Black,
                            1.0f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
                .testTag("synced_lyrics_list")
        ) {
            if (document.syncMode == LyricsSyncMode.PLAIN_TEXT) {
                itemsIndexed(document.lines, key = { idx, _ -> "plain_$idx" }) { _, line ->
                    Text(
                        text = line.fullText,
                        style = TextStyle(
                            fontFamily = PureBitSansFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = if (style == LyricsViewportStyle.CINEMA) 20.sp else 15.sp,
                            lineHeight = if (style == LyricsViewportStyle.CINEMA) 30.sp else 22.sp
                        ),
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.88f),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                // Intro instrumental breathing dots before line 0
                if (instrumentalProgress != null && activeLineIndex == -1 && livePositionMs < document.lines.first().startMs) {
                    item(key = "intro_breathing_dots") {
                        InstrumentalBreathingIndicator(
                            progress = instrumentalProgress ?: 0f,
                            accentColor = ext.hiResGold,
                            alignment = document.lines.first().alignment
                        )
                    }
                }

                itemsIndexed(
                    items = document.lines,
                    key = { idx, line -> "${idx}_${line.startMs}" }
                ) { index, line ->
                    val isActive = index == activeLineIndex
                    val isPast = activeLineIndex > index ||
                        (activeLineIndex == -1 && line.endMs > 0L && livePositionMs > line.endMs)

                    LyricsLineItem(
                        line = line,
                        isActive = isActive,
                        isPast = isPast,
                        livePositionMsProvider = { livePositionMs },
                        primaryTextSize = primaryTextSize,
                        primaryLineHeight = primaryLineHeight,
                        bgVocalTextSize = bgVocalTextSize,
                        bgVocalLineHeight = bgVocalLineHeight,
                        onTapSeek = {
                            isManualScrollLocked = false
                            onSeekTo(line.startMs)
                        }
                    )

                    // Show calm breathing dots after a line when an extended instrumental break follows
                    val nextLine = document.lines.getOrNull(index + 1)
                    if (nextLine != null &&
                        instrumentalProgress != null &&
                        activeLineIndex == -1 &&
                        livePositionMs > line.endMs &&
                        livePositionMs < nextLine.startMs
                    ) {
                        Spacer(modifier = Modifier.height(10.dp))
                        InstrumentalBreathingIndicator(
                            progress = instrumentalProgress ?: 0f,
                            accentColor = ext.hiResGold,
                            alignment = nextLine.alignment
                        )
                    }
                }
            }
        }

        // Floating "Resume Sync" Hi-Res Gold Pill when user scrolls manually
        AnimatedVisibility(
            visible = isManualScrollLocked && document.isSynced,
            enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        ) {
            Surface(
                onClick = {
                    isManualScrollLocked = false
                    scope.launch {
                        val targetOffset = if (viewportHeightPx > 0) {
                            -(viewportHeightPx * if (style == LyricsViewportStyle.CINEMA) 0.30f else 0.24f).toInt()
                        } else 0
                        runCatching {
                            listState.animateScrollToItem(
                                index = scrollTargetIndex.coerceIn(0, document.lines.lastIndex),
                                scrollOffset = targetOffset
                            )
                        }
                    }
                },
                color = ext.hiResGoldContainer,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.8f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .testTag("resume_lyrics_sync_btn")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MyLocation,
                        contentDescription = null,
                        tint = ext.hiResGold,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Resume Sync",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.hiResGold
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsLineItem(
    line: LyricsLine,
    isActive: Boolean,
    isPast: Boolean,
    livePositionMsProvider: () -> Long,
    primaryTextSize: androidx.compose.ui.unit.TextUnit,
    primaryLineHeight: androidx.compose.ui.unit.TextUnit,
    bgVocalTextSize: androidx.compose.ui.unit.TextUnit,
    bgVocalLineHeight: androidx.compose.ui.unit.TextUnit,
    onTapSeek: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val onBg = MaterialTheme.colorScheme.onBackground
    val isRightAligned = line.alignment == LyricsLineAlignment.END
    val horizontalAlign = if (isRightAligned) Alignment.End else Alignment.Start
    val textAlign = if (isRightAligned) TextAlign.End else TextAlign.Start
    val scaleOrigin = if (isRightAligned) TransformOrigin(1f, 0.5f) else TransformOrigin(0f, 0.5f)

    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.03f else 0.985f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "lyric_line_scale"
    )

    val inactiveColor by animateColorAsState(
        targetValue = when {
            isActive -> onBg
            isPast -> onBg.copy(alpha = 0.34f)
            else -> onBg.copy(alpha = 0.48f)
        },
        animationSpec = tween(durationMillis = 220),
        label = "lyric_line_color"
    )

    Column(
        horizontalAlignment = horizontalAlign,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapSeek
            )
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = scaleOrigin
            }
            .padding(vertical = 2.dp)
    ) {
        val baseStyle = TextStyle(
            fontFamily = PureBitSansFont,
            fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
            fontSize = primaryTextSize,
            lineHeight = primaryLineHeight,
            letterSpacing = (-0.2).sp,
            textAlign = textAlign
        )

        if (isActive && line.hasSyllables) {
            // Isolated recomposition scope: only the active line reads the 60fps clock
            ActiveSyllableLineText(
                syllables = line.syllables,
                livePositionMsProvider = livePositionMsProvider,
                style = baseStyle,
                sungColor = onBg,
                accentColor = ext.hiResGold,
                upcomingColor = onBg.copy(alpha = 0.34f)
            )
        } else {
            Text(
                text = line.fullText,
                style = baseStyle,
                color = inactiveColor,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Background vocals (TTML ttm:role="x-bg")
        if (line.backgroundVocals.isNotEmpty()) {
            Spacer(modifier = Modifier.height(3.dp))
            for (bg in line.backgroundVocals) {
                val bgStyle = TextStyle(
                    fontFamily = PureBitSansFont,
                    fontWeight = FontWeight.Medium,
                    fontStyle = FontStyle.Italic,
                    fontSize = bgVocalTextSize,
                    lineHeight = bgVocalLineHeight,
                    textAlign = textAlign
                )
                if (isActive && bg.hasSyllables) {
                    ActiveSyllableLineText(
                        syllables = bg.syllables,
                        livePositionMsProvider = livePositionMsProvider,
                        style = bgStyle,
                        sungColor = onBg.copy(alpha = 0.78f),
                        accentColor = ext.hiResGold.copy(alpha = 0.9f),
                        upcomingColor = onBg.copy(alpha = 0.28f)
                    )
                } else {
                    Text(
                        text = bg.fullText,
                        style = bgStyle,
                        color = if (isActive) onBg.copy(alpha = 0.68f) else onBg.copy(alpha = 0.28f),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveSyllableLineText(
    syllables: List<LyricsSyllable>,
    livePositionMsProvider: () -> Long,
    style: TextStyle,
    sungColor: Color,
    accentColor: Color,
    upcomingColor: Color
) {
    val posMs = livePositionMsProvider()
    val annotated = LyricsSyncEngine.buildSyllableSweepText(
        syllables = syllables,
        positionMs = posMs,
        sungColor = sungColor,
        accentColor = accentColor,
        upcomingColor = upcomingColor
    )
    Text(
        text = annotated,
        style = style,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun InstrumentalBreathingIndicator(
    progress: Float,
    accentColor: Color,
    alignment: LyricsLineAlignment
) {
    val infinite = rememberInfiniteTransition(label = "instrumental_breathe")
    val pulse by infinite.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_pulse"
    )

    val rowArrangement = if (alignment == LyricsLineAlignment.END) {
        Arrangement.End
    } else {
        Arrangement.Start
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = rowArrangement,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(3) { dotIdx ->
                val threshold = (dotIdx + 1) / 3f
                val fill = ((progress - (dotIdx / 3f)) * 3f).coerceIn(0f, 1f)
                val dotAlpha = 0.26f + 0.74f * fill
                val dotScale = if (progress >= threshold - 0.33f && progress <= threshold + 0.1f) pulse else 1f
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .graphicsLayer {
                            scaleX = dotScale
                            scaleY = dotScale
                        }
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = dotAlpha))
                )
            }
        }
    }
}
