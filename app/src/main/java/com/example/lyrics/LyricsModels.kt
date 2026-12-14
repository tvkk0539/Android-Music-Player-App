package com.example.lyrics

enum class LyricsSyncMode(val badgeLabel: String) {
    SYLLABLE_TTML("TTML · SYLLABLE"),
    SYLLABLE_ELRC("LRC · SYLLABLE"),
    LINE_LRC("LRC · SYNCED"),
    PLAIN_TEXT("LYRICS · TEXT")
}

enum class LyricsSourceType(val label: String) {
    ATTACHED_FILE("Attached File"),
    SIDECAR_FILE("Folder Sidecar"),
    EMBEDDED_TAG("Embedded Tag"),
    SERVER_CACHE("OpenSubsonic Server")
}

enum class LyricsLineAlignment {
    START,
    END
}

data class LyricsSyllable(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

data class LyricsLine(
    val startMs: Long,
    val endMs: Long,
    val fullText: String,
    val syllables: List<LyricsSyllable> = emptyList(),
    val backgroundVocals: List<LyricsLine> = emptyList(),
    val alignment: LyricsLineAlignment = LyricsLineAlignment.START
) {
    val hasSyllables: Boolean
        get() = syllables.isNotEmpty()
}

data class LyricsDocument(
    val syncMode: LyricsSyncMode,
    val sourceType: LyricsSourceType,
    val sourceDetail: String,
    val lines: List<LyricsLine>,
    val hasMultiAgent: Boolean = false
) {
    val isSynced: Boolean
        get() = syncMode != LyricsSyncMode.PLAIN_TEXT

    val isSyllableSynced: Boolean
        get() = syncMode == LyricsSyncMode.SYLLABLE_TTML || syncMode == LyricsSyncMode.SYLLABLE_ELRC
}
