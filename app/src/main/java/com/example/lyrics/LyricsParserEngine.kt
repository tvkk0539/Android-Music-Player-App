package com.example.lyrics

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

/**
 * Unified 100% offline parser engine for:
 * - TTML (`.ttml` / `.xml`, including Apple Music syllable `<span>` timings, duet `ttm:agent` alignment,
 *   and `ttm:role="x-bg"` background vocal containers)
 * - Enhanced LRC (`.lrc` with `<mm:ss.xx>` or `<mm:ss.xxx>` word/syllable timestamps)
 * - Standard LRC (`.lrc` with single or repeated `[mm:ss.xx]` line timestamps + `[offset:]`)
 * - Plain unsynced lyrics fallback
 */
object LyricsParserEngine {

    private val LRC_LINE_TAG_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val ELRC_WORD_TAG_REGEX = Regex("""<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val LRC_OFFSET_REGEX = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val LRC_META_TAG_REGEX = Regex("""^\[(ti|ar|al|au|lr|length|by|re|tool|ve):.*]$""", RegexOption.IGNORE_CASE)

    fun parseAuto(
        rawText: String,
        sourceType: LyricsSourceType,
        sourceDetail: String,
        fileExtensionHint: String = ""
    ): LyricsDocument? {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isBlank()) return null

        val ext = fileExtensionHint.lowercase()
        val looksLikeTtml = ext == "ttml" || ext == "xml" ||
            (cleaned.contains("<tt", ignoreCase = true) && cleaned.contains("<p", ignoreCase = true))

        if (looksLikeTtml) {
            parseTtml(cleaned, sourceType, sourceDetail)?.let { return it }
        }

        if (LRC_LINE_TAG_REGEX.containsMatchIn(cleaned)) {
            parseLrc(cleaned, sourceType, sourceDetail)?.let { return it }
        }

        return parsePlainText(cleaned, sourceType, sourceDetail)
    }

    fun parseTtml(
        xml: String,
        sourceType: LyricsSourceType,
        sourceDetail: String
    ): LyricsDocument? {
        val lines = mutableListOf<LyricsLine>()
        val seenAgents = LinkedHashSet<String>()

        try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
                // Explicitly disable DTD/external entity processing for XXE safety
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name.equals("p", ignoreCase = true)) {
                    val pLine = parseTtmlParagraph(parser, seenAgents)
                    if (pLine != null) {
                        lines.add(pLine)
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Throwable) {
            return null
        }

        if (lines.isEmpty()) return null

        val sorted = lines.sortedBy { it.startMs }
        val normalized = finalizeLineEndTimes(sorted)
        val hasSyllables = normalized.any { it.hasSyllables }
        val hasMultiAgent = seenAgents.size > 1

        return LyricsDocument(
            syncMode = if (hasSyllables) LyricsSyncMode.SYLLABLE_TTML else LyricsSyncMode.LINE_LRC,
            sourceType = sourceType,
            sourceDetail = sourceDetail,
            lines = normalized,
            hasMultiAgent = hasMultiAgent
        )
    }

    private fun parseTtmlParagraph(
        parser: XmlPullParser,
        seenAgents: LinkedHashSet<String>
    ): LyricsLine? {
        val pStartMs = parseTtmlTimeMs(getAttr(parser, "begin"))
        val pEndMs = parseTtmlTimeMs(getAttr(parser, "end"))
        val pDurMs = parseTtmlTimeMs(getAttr(parser, "dur"))
        val agent = getAttr(parser, "agent").trim()

        if (agent.isNotEmpty()) {
            seenAgents.add(agent)
        }
        val alignment = if (agent.isNotEmpty() && seenAgents.size > 1 && agent != seenAgents.first()) {
            LyricsLineAlignment.END
        } else {
            LyricsLineAlignment.START
        }

        val mainSyllables = mutableListOf<LyricsSyllable>()
        val mainFullText = StringBuilder()
        val bgVocals = mutableListOf<LyricsLine>()

        var depth = 1
        while (depth > 0) {
            val next = parser.next()
            when (next) {
                XmlPullParser.START_TAG -> {
                    if (parser.name.equals("span", ignoreCase = true)) {
                        val role = getAttr(parser, "role")
                        if (role.equals("x-bg", ignoreCase = true)) {
                            val bgLine = parseBackgroundVocalSpan(parser, pStartMs, pEndMs, alignment)
                            if (bgLine != null) {
                                bgVocals.add(bgLine)
                            }
                            // parseBackgroundVocalSpan consumes its own END_TAG
                        } else {
                            val spanStart = parseTtmlTimeMs(getAttr(parser, "begin"))
                            val spanEnd = parseTtmlTimeMs(getAttr(parser, "end"))
                            val spanDur = parseTtmlTimeMs(getAttr(parser, "dur"))
                            val spanText = readElementText(parser)
                            if (spanText.isNotEmpty()) {
                                mainFullText.append(spanText)
                                if (spanStart != null) {
                                    val resolvedEnd = spanEnd
                                        ?: if (spanDur != null) spanStart + spanDur else -1L
                                    mainSyllables.add(
                                        LyricsSyllable(
                                            text = spanText,
                                            startMs = spanStart,
                                            endMs = resolvedEnd
                                        )
                                    )
                                }
                            }
                        }
                    } else if (parser.name.equals("br", ignoreCase = true)) {
                        mainFullText.append(' ')
                        if (mainSyllables.isNotEmpty()) {
                            val last = mainSyllables.removeAt(mainSyllables.lastIndex)
                            mainSyllables.add(last.copy(text = last.text + " "))
                        }
                        depth++
                    } else {
                        depth++
                    }
                }

                XmlPullParser.TEXT -> {
                    val raw = parser.text.orEmpty()
                    val normalized = raw.replace(Regex("""[\r\n\t]+"""), " ")
                    if (normalized.isNotEmpty()) {
                        // Preserve inter-span spaces accurately so words never glue together
                        if (normalized.isBlank()) {
                            if (mainFullText.isNotEmpty() && !mainFullText.endsWith(" ")) {
                                mainFullText.append(' ')
                                if (mainSyllables.isNotEmpty()) {
                                    val last = mainSyllables.removeAt(mainSyllables.lastIndex)
                                    if (!last.text.endsWith(" ")) {
                                        mainSyllables.add(last.copy(text = last.text + " "))
                                    } else {
                                        mainSyllables.add(last)
                                    }
                                }
                            }
                        } else {
                            mainFullText.append(normalized)
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    depth--
                }

                XmlPullParser.END_DOCUMENT -> break
            }
        }

        val cleanFullText = mainFullText.toString().replace(Regex("""\s{2,}"""), " ").trim()
        if (cleanFullText.isEmpty() && bgVocals.isEmpty()) return null

        val resolvedStart = pStartMs
            ?: mainSyllables.firstOrNull()?.startMs
            ?: bgVocals.firstOrNull()?.startMs
            ?: return null

        val resolvedEnd = pEndMs
            ?: if (pDurMs != null) resolvedStart + pDurMs else null
            ?: mainSyllables.lastOrNull()?.endMs?.takeIf { it > resolvedStart }
            ?: bgVocals.lastOrNull()?.endMs?.takeIf { it > resolvedStart }
            ?: -1L

        val finalizedSyllables = finalizeSyllables(mainSyllables, resolvedEnd)

        return LyricsLine(
            startMs = resolvedStart.coerceAtLeast(0L),
            endMs = resolvedEnd,
            fullText = cleanFullText,
            syllables = finalizedSyllables,
            backgroundVocals = bgVocals,
            alignment = alignment
        )
    }

    private fun parseBackgroundVocalSpan(
        parser: XmlPullParser,
        parentStartMs: Long?,
        parentEndMs: Long?,
        alignment: LyricsLineAlignment
    ): LyricsLine? {
        val bgStart = parseTtmlTimeMs(getAttr(parser, "begin")) ?: parentStartMs
        val bgEnd = parseTtmlTimeMs(getAttr(parser, "end")) ?: parentEndMs
        val bgSyllables = mutableListOf<LyricsSyllable>()
        val bgText = StringBuilder()

        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    if (parser.name.equals("span", ignoreCase = true)) {
                        val sStart = parseTtmlTimeMs(getAttr(parser, "begin"))
                        val sEnd = parseTtmlTimeMs(getAttr(parser, "end"))
                        val text = readElementText(parser)
                        if (text.isNotEmpty()) {
                            bgText.append(text)
                            if (sStart != null) {
                                bgSyllables.add(LyricsSyllable(text, sStart, sEnd ?: -1L))
                            }
                        }
                    } else {
                        depth++
                    }
                }
                XmlPullParser.TEXT -> {
                    val raw = parser.text.orEmpty().replace(Regex("""[\r\n\t]+"""), " ")
                    if (raw.isNotEmpty()) {
                        if (raw.isBlank()) {
                            if (bgText.isNotEmpty() && !bgText.endsWith(" ")) {
                                bgText.append(' ')
                                if (bgSyllables.isNotEmpty()) {
                                    val last = bgSyllables.removeAt(bgSyllables.lastIndex)
                                    if (!last.text.endsWith(" ")) {
                                        bgSyllables.add(last.copy(text = last.text + " "))
                                    } else {
                                        bgSyllables.add(last)
                                    }
                                }
                            }
                        } else {
                            bgText.append(raw)
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }

        val cleaned = bgText.toString().replace(Regex("""\s{2,}"""), " ").trim()
        if (cleaned.isEmpty()) return null
        val start = bgStart ?: bgSyllables.firstOrNull()?.startMs ?: 0L
        val end = bgEnd ?: bgSyllables.lastOrNull()?.endMs?.takeIf { it > start } ?: (start + 2500L)
        return LyricsLine(
            startMs = start.coerceAtLeast(0L),
            endMs = end,
            fullText = cleaned,
            syllables = finalizeSyllables(bgSyllables, end),
            alignment = alignment
        )
    }

    private fun readElementText(parser: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.TEXT -> sb.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString().replace(Regex("""[\r\n\t]+"""), " ")
    }

    private fun getAttr(parser: XmlPullParser, localName: String): String {
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            if (name.equals(localName, ignoreCase = true) ||
                name.substringAfter(':').equals(localName, ignoreCase = true)
            ) {
                return parser.getAttributeValue(i).orEmpty()
            }
        }
        return ""
    }

    fun parseLrc(
        rawLrc: String,
        sourceType: LyricsSourceType,
        sourceDetail: String
    ): LyricsDocument? {
        var offsetMs = 0L
        LRC_OFFSET_REGEX.find(rawLrc)?.let { match ->
            offsetMs = match.groupValues[1].toLongOrNull() ?: 0L
        }

        val parsedLines = mutableListOf<LyricsLine>()
        var foundAnyEnhancedSyllable = false

        for (rawLine in rawLrc.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (LRC_META_TAG_REGEX.matches(line) || LRC_OFFSET_REGEX.matches(line)) continue

            val matches = LRC_LINE_TAG_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue

            val lastTagEnd = matches.last().range.last + 1
            val content = line.substring(lastTagEnd).trim()
            if (content.isEmpty()) continue

            val lineTimes = matches.map { m ->
                (parseMinSecFracMs(m.groupValues[1], m.groupValues[2], m.groupValues[3]) + offsetMs)
                    .coerceAtLeast(0L)
            }

            val wordMatches = ELRC_WORD_TAG_REGEX.findAll(content).toList()
            if (wordMatches.isNotEmpty()) {
                foundAnyEnhancedSyllable = true
                val syllables = buildEnhancedLrcSyllables(content, wordMatches, offsetMs)
                val plain = content.replace(ELRC_WORD_TAG_REGEX, "").replace(Regex("""\s{2,}"""), " ").trim()
                if (plain.isNotEmpty()) {
                    for (lineStart in lineTimes) {
                        val delta = if (syllables.isNotEmpty() && lineTimes.size > 1) {
                            lineStart - lineTimes.first()
                        } else 0L
                        val shifted = if (delta == 0L) syllables else syllables.map { s ->
                            s.copy(
                                startMs = (s.startMs + delta).coerceAtLeast(0L),
                                endMs = if (s.endMs > 0L) (s.endMs + delta).coerceAtLeast(0L) else -1L
                            )
                        }
                        parsedLines.add(
                            LyricsLine(
                                startMs = lineStart,
                                endMs = shifted.lastOrNull()?.endMs?.takeIf { it > lineStart } ?: -1L,
                                fullText = plain,
                                syllables = shifted
                            )
                        )
                    }
                }
            } else {
                for (lineStart in lineTimes) {
                    parsedLines.add(
                        LyricsLine(
                            startMs = lineStart,
                            endMs = -1L,
                            fullText = content
                        )
                    )
                }
            }
        }

        if (parsedLines.isEmpty()) return null

        val sorted = parsedLines.sortedBy { it.startMs }
        val finalized = finalizeLineEndTimes(sorted)

        return LyricsDocument(
            syncMode = if (foundAnyEnhancedSyllable) LyricsSyncMode.SYLLABLE_ELRC else LyricsSyncMode.LINE_LRC,
            sourceType = sourceType,
            sourceDetail = sourceDetail,
            lines = finalized
        )
    }

    private fun buildEnhancedLrcSyllables(
        content: String,
        wordMatches: List<MatchResult>,
        offsetMs: Long
    ): List<LyricsSyllable> {
        val raw = mutableListOf<LyricsSyllable>()

        // Capture any text that precedes the very first inline <mm:ss.xx> tag
        val firstMatchStart = wordMatches.first().range.first
        if (firstMatchStart > 0) {
            val leadingText = content.substring(0, firstMatchStart)
            if (leadingText.isNotEmpty()) {
                val firstTime = (parseMinSecFracMs(
                    wordMatches.first().groupValues[1],
                    wordMatches.first().groupValues[2],
                    wordMatches.first().groupValues[3]
                ) + offsetMs).coerceAtLeast(0L)
                raw.add(LyricsSyllable(leadingText, (firstTime - 250L).coerceAtLeast(0L), firstTime))
            }
        }

        for (i in wordMatches.indices) {
            val current = wordMatches[i]
            val startMs = (parseMinSecFracMs(
                current.groupValues[1],
                current.groupValues[2],
                current.groupValues[3]
            ) + offsetMs).coerceAtLeast(0L)

            val textStart = current.range.last + 1
            val textEnd = if (i + 1 < wordMatches.size) wordMatches[i + 1].range.first else content.length
            val text = content.substring(textStart, textEnd)
            val nextStartMs = if (i + 1 < wordMatches.size) {
                val nxt = wordMatches[i + 1]
                (parseMinSecFracMs(nxt.groupValues[1], nxt.groupValues[2], nxt.groupValues[3]) + offsetMs)
                    .coerceAtLeast(startMs)
            } else {
                -1L
            }

            if (text.isNotEmpty()) {
                raw.add(LyricsSyllable(text = text, startMs = startMs, endMs = nextStartMs))
            } else if (raw.isNotEmpty() && raw.last().endMs <= 0L) {
                // Trailing closing timestamp tag (e.g., `<00:15.40>` at end of line)
                val last = raw.removeAt(raw.lastIndex)
                raw.add(last.copy(endMs = startMs.coerceAtLeast(last.startMs + 80L)))
            }
        }
        return raw
    }

    fun parsePlainText(
        rawText: String,
        sourceType: LyricsSourceType,
        sourceDetail: String
    ): LyricsDocument? {
        val lines = rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { text ->
                LyricsLine(
                    startMs = 0L,
                    endMs = 0L,
                    fullText = text
                )
            }
            .toList()
        if (lines.isEmpty()) return null
        return LyricsDocument(
            syncMode = LyricsSyncMode.PLAIN_TEXT,
            sourceType = sourceType,
            sourceDetail = sourceDetail,
            lines = lines
        )
    }

    internal fun finalizeLineEndTimes(sorted: List<LyricsLine>): List<LyricsLine> {
        return sorted.mapIndexed { idx, line ->
            val nextStart = sorted.getOrNull(idx + 1)?.startMs
            val resolvedEnd = when {
                line.endMs > line.startMs -> line.endMs
                nextStart != null && nextStart > line.startMs -> nextStart
                else -> line.startMs + DEFAULT_LAST_LINE_DURATION_MS
            }
            val finalizedSyllables = finalizeSyllables(line.syllables, resolvedEnd)
            line.copy(endMs = resolvedEnd, syllables = finalizedSyllables)
        }
    }

    private fun finalizeSyllables(syllables: List<LyricsSyllable>, lineEndMs: Long): List<LyricsSyllable> {
        if (syllables.isEmpty()) return emptyList()
        return syllables.mapIndexed { idx, s ->
            val nextStart = syllables.getOrNull(idx + 1)?.startMs
            val resolvedEnd = when {
                s.endMs > s.startMs -> s.endMs
                nextStart != null && nextStart > s.startMs -> nextStart
                lineEndMs > s.startMs -> lineEndMs
                else -> s.startMs + 350L
            }
            s.copy(endMs = resolvedEnd)
        }
    }

    /**
     * Parses TTML clock expressions:
     * - `HH:MM:SS.mmm` / `MM:SS.mmm` / `SS.mmm`
     * - `12.345s`, `12345ms`, `1.5m`
     */
    fun parseTtmlTimeMs(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // Metric suffixes
        if (trimmed.endsWith("ms", ignoreCase = true)) {
            return trimmed.dropLast(2).toDoubleOrNull()?.toLong()
        }
        if (trimmed.endsWith("s", ignoreCase = true)) {
            return trimmed.dropLast(1).toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        if (trimmed.endsWith("m", ignoreCase = true)) {
            return trimmed.dropLast(1).toDoubleOrNull()?.let { (it * 60_000.0).toLong() }
        }

        // Colon clock expression
        val parts = trimmed.split(':')
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            2 -> {
                val mins = parts[0].toLongOrNull() ?: return null
                val secs = parts[1].toDoubleOrNull() ?: return null
                mins * 60_000L + (secs * 1000.0).toLong()
            }
            3 -> {
                val hrs = parts[0].toLongOrNull() ?: return null
                val mins = parts[1].toLongOrNull() ?: return null
                val secs = parts[2].toDoubleOrNull() ?: return null
                hrs * 3_600_000L + mins * 60_000L + (secs * 1000.0).toLong()
            }
            else -> null
        }
    }

    private fun parseMinSecFracMs(minStr: String, secStr: String, fracStr: String): Long {
        val mins = minStr.toLongOrNull() ?: 0L
        val secs = secStr.toLongOrNull() ?: 0L
        val fracMs = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return mins * 60_000L + secs * 1000L + fracMs
    }

    private const val DEFAULT_LAST_LINE_DURATION_MS = 5_000L
}
