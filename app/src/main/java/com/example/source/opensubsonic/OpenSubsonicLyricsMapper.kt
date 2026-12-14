package com.example.source.opensubsonic

import com.example.lyrics.LyricsDocument
import com.example.lyrics.LyricsLine
import com.example.lyrics.LyricsParserEngine
import com.example.lyrics.LyricsSourceType
import com.example.lyrics.LyricsSyncMode
import java.util.Locale

/**
 * Pure-Kotlin mapper converting OpenSubsonic structured lyrics (`/rest/getLyricsBySongId`) and
 * classic Subsonic plain lyrics (`/rest/getLyrics`) into PureBit's [LyricsDocument] model,
 * serializing them losslessly for app-private offline caching, and enforcing PureBit's strict
 * offline-first priority order:
 *
 * 1. User-Attached File (`ATTACHED_FILE`)
 * 2. Same-Folder Sidecar (`SIDECAR_FILE`)
 * 3. Embedded Audio Tags (`EMBEDDED_TAG`)
 * 4. Optional OpenSubsonic Server Cache (`SERVER_CACHE`)
 */
object OpenSubsonicLyricsMapper {

    private const val DEFAULT_LAST_LINE_DURATION_MS = 6_000L
    private const val MAX_LYRIC_LINES = 5_000

    /**
     * Maps an [OpenSubsonicLyricsPayload] into a PureBit [LyricsDocument].
     *
     * - Structured synced payloads (`synced == true` with millisecond `startMs` timestamps) are
     *   offset-adjusted, sorted, and mapped to [LyricsSyncMode.LINE_LRC] (or [LyricsSyncMode.SYLLABLE_ELRC]
     *   if the server embedded enhanced LRC `<mm:ss.xxx>` word tags inside lines).
     * - Classic unsynced payloads that actually contain LRC `[mm:ss.xx]` or TTML markup are
     *   automatically upgraded through [LyricsParserEngine.parseAuto].
     * - Plain unsynced text maps cleanly to [LyricsSyncMode.PLAIN_TEXT].
     */
    fun mapToLyricsDocument(
        payload: OpenSubsonicLyricsPayload,
        sourceDetail: String = "OpenSubsonic Server"
    ): LyricsDocument? {
        if (payload.lines.isEmpty()) return null
        val boundedLines = payload.lines.take(MAX_LYRIC_LINES)
        val detail = buildSourceDetail(sourceDetail, payload.lang)

        val syncedEntries = boundedLines.filter { it.startMs != null }
        if (payload.synced && syncedEntries.isNotEmpty()) {
            val lrcLines = syncedEntries
                .map { entry ->
                    val adjustedStart = ((entry.startMs ?: 0L) + payload.offsetMs).coerceAtLeast(0L)
                    adjustedStart to entry.text.trim()
                }
                .filter { (_, text) -> text.isNotEmpty() }
                .sortedBy { (startMs, _) -> startMs }

            if (lrcLines.isEmpty()) return null

            // Check if the server included enhanced LRC syllable tags (<mm:ss.xx>) inside lines
            val containsInlineSyllableTags = lrcLines.any { (_, text) ->
                ENHANCED_LRC_TAG_REGEX.containsMatchIn(text)
            }
            if (containsInlineSyllableTags) {
                val synthesizedLrc = lrcLines.joinToString("\n") { (startMs, text) ->
                    "${formatLrcTimestamp(startMs)}$text"
                }
                LyricsParserEngine.parseAuto(
                    rawText = synthesizedLrc,
                    sourceType = LyricsSourceType.SERVER_CACHE,
                    sourceDetail = detail,
                    fileExtensionHint = "lrc"
                )?.let { return it }
            }

            val finalized = lrcLines.mapIndexed { idx, (startMs, text) ->
                val nextStart = lrcLines.getOrNull(idx + 1)?.first
                val endMs = when {
                    nextStart != null && nextStart > startMs -> nextStart
                    else -> startMs + DEFAULT_LAST_LINE_DURATION_MS
                }
                LyricsLine(
                    startMs = startMs,
                    endMs = endMs,
                    fullText = text
                )
            }

            return LyricsDocument(
                syncMode = LyricsSyncMode.LINE_LRC,
                sourceType = LyricsSourceType.SERVER_CACHE,
                sourceDetail = detail,
                lines = finalized
            )
        }

        // Unsynced payload — check if a classic Subsonic server returned raw LRC or TTML text
        val joinedRaw = boundedLines
            .map { it.text.trimEnd() }
            .joinToString("\n")
            .trim()
        if (joinedRaw.isEmpty()) return null

        return LyricsParserEngine.parseAuto(
            rawText = joinedRaw,
            sourceType = LyricsSourceType.SERVER_CACHE,
            sourceDetail = detail
        )
    }

    /**
     * Serializes a server-fetched [LyricsDocument] for app-private offline caching so synced
     * millisecond timings survive offline reloads losslessly.
     *
     * @return Pair of `(extension, utf8Content)` where extension is `"lrc"` or `"txt"`.
     */
    fun serializeForOfflineCache(document: LyricsDocument): Pair<String, String> {
        if (!document.isSynced) {
            val plain = document.lines.joinToString("\n") { it.fullText }
            return "txt" to plain
        }

        val lrc = buildString {
            document.lines.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                append(formatLrcTimestamp(line.startMs))
                if (line.hasSyllables) {
                    line.syllables.forEach { syl ->
                        append(formatElrcSyllableTimestamp(syl.startMs))
                        append(syl.text)
                    }
                } else {
                    append(line.fullText)
                }
            }
        }
        return "lrc" to lrc
    }

    /**
     * Enforces PureBit's non-negotiable 4-tier lyrics precedence:
     * `Attached > Local Sidecar > Embedded Audio Tag > Optional Server Cache`.
     */
    fun resolveWithStrictPriority(
        attached: LyricsDocument?,
        sidecar: LyricsDocument?,
        embedded: LyricsDocument?,
        serverCached: LyricsDocument?
    ): LyricsDocument? {
        return attached ?: sidecar ?: embedded ?: serverCached
    }

    /**
     * Formats milliseconds as standard millisecond-precision LRC `[mm:ss.SSS]`.
     */
    fun formatLrcTimestamp(timeMs: Long): String {
        val clamped = timeMs.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "[%02d:%02d.%03d]", minutes, seconds, millis)
    }

    private fun formatElrcSyllableTimestamp(timeMs: Long): String {
        val clamped = timeMs.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "<%02d:%02d.%03d>", minutes, seconds, millis)
    }

    private fun buildSourceDetail(base: String, lang: String): String {
        val cleanBase = base.trim().ifEmpty { "OpenSubsonic Server" }
        val cleanLang = lang.trim()
        return if (cleanLang.isNotEmpty() && !cleanLang.equals("xxx", ignoreCase = true)) {
            "$cleanBase (${cleanLang.uppercase(Locale.US)})"
        } else {
            cleanBase
        }
    }

    private val ENHANCED_LRC_TAG_REGEX = Regex("""<\d{1,2}:\d{2}(?:[.:]\d{1,3})?>""")
}
