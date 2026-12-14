package com.example.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Log
import com.example.BuildConfig
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class ReportSeverity(val tag: String, val displayLabel: String) {
    FATAL("FATAL", "Crash"),
    NON_FATAL("ERROR", "Playback / Runtime Error"),
    MANUAL("SNAPSHOT", "Bug Report Snapshot")
}

data class CrashReportSummary(
    val id: String,
    val fileName: String,
    val severity: ReportSeverity,
    val timestampMs: Long,
    val formattedTime: String,
    val exceptionTitle: String,
    val messagePreview: String,
    val threadName: String,
    val fileSizeBytes: Long
)

data class CrashReport(
    val summary: CrashReportSummary,
    val fullContent: String,
    val file: File
)

/**
 * Zero-dependency, crash-proof local flight recorder and uncaught exception catcher.
 *
 * Architectural design invariants:
 * - Never touches Room, DataStore, or Coroutines during an uncaught exception.
 * - Uses atomic file writes (temp file + fsync + rename) into app-private filesDir/crash_reports/.
 * - Guards against re-entrant crash loops via AtomicBoolean and always delegates back to the
 *   previous default UncaughtExceptionHandler so Android completes process teardown cleanly.
 * - Captures a bounded 40-event in-memory breadcrumb trail (privacy-safe; never logs passwords/tokens)
 *   plus live audio engine telemetry and memory headroom.
 */
object CrashReportManager {

    private const val TAG = "PureBitDiagnostics"
    const val DEVELOPER_EMAIL = "tvkishorkumar001@gmail.com"

    private const val CRASH_DIR_NAME = "crash_reports"
    private const val PENDING_PROMPT_FILE = "pending_prompt_id.txt"
    private const val MAX_STORED_REPORTS = 15
    private const val MAX_BREADCRUMBS = 40

    private val isInstalled = AtomicBoolean(false)
    private val isHandlingCrash = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var liveContextProvider: (() -> Map<String, String>)? = null

    private val breadcrumbLock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)

    /**
     * Installs the global uncaught exception handler as early as possible in Application.onCreate().
     */
    fun install(context: Context) {
        appContext = context.applicationContext
        if (!isInstalled.compareAndSet(false, true)) return

        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            handleUncaughtException(thread, throwable)
        }
        recordBreadcrumb("APP", "PureBit v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) started")
    }

    /**
     * Registers a lightweight, lock-free snapshot callback (e.g. current audio output device,
     * active sample rate, bit-perfect lock state) that is read safely when a report is written.
     */
    fun registerLiveContextProvider(provider: () -> Map<String, String>) {
        liveContextProvider = provider
    }

    /**
     * Records a privacy-safe diagnostic breadcrumb in the in-memory flight recorder ring buffer.
     * Automatically redacts sensitive query parameters and authorization tokens.
     */
    fun recordBreadcrumb(category: String, message: String) {
        val ts = formatClockTime(System.currentTimeMillis())
        val sanitized = sanitizeDiagnosticText(message).replace('\n', ' ').take(180)
        val entry = "$ts [$category] $sanitized"
        synchronized(breadcrumbLock) {
            if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                breadcrumbs.removeFirst()
            }
            breadcrumbs.addLast(entry)
        }
    }

    /**
     * Crash-safe redactor removing OpenSubsonic auth tokens (`u`, `t`, `s`, `p`, `apiKey`),
     * embedded URL userinfo, and `Authorization: Basic/Bearer ...` headers before persistence.
     */
    internal fun sanitizeDiagnosticText(raw: String): String {
        if (raw.isEmpty()) return raw
        return runCatching {
            OpenSubsonicAuthSigner.redactUrl(raw)
        }.getOrElse {
            raw
        }
    }

    /**
     * Persists a non-fatal runtime or playback error report so the user can inspect or email it
     * from Settings → Crash Reports & Diagnostics without interrupting playback.
     */
    fun recordNonFatal(tag: String, message: String, throwable: Throwable? = null): CrashReport? {
        recordBreadcrumb("ERROR/$tag", "$message${throwable?.let { " (${it.javaClass.simpleName})" } ?: ""}")
        val ctx = appContext ?: return null
        return runCatching {
            val report = writeReportToDisk(
                context = ctx,
                severity = ReportSeverity.NON_FATAL,
                thread = Thread.currentThread(),
                throwable = throwable,
                customTitle = "$tag: ${throwable?.javaClass?.simpleName ?: "Runtime Error"}",
                customMessage = message,
                markPendingPrompt = false
            )
            pruneOldReports(ctx)
            report
        }.onFailure {
            Log.w(TAG, "Unable to persist non-fatal diagnostic report", it)
        }.getOrNull()
    }

    /**
     * Generates a full live diagnostic snapshot (device info, memory, live audio signal path,
     * and recent breadcrumbs) for reporting non-crashing bugs like audio stutter or UI issues.
     */
    fun createManualSnapshot(userNote: String = ""): CrashReport? {
        recordBreadcrumb("DIAGNOSTICS", "Manual diagnostic snapshot captured by user")
        val ctx = appContext ?: return null
        val summaryNote = userNote.trim().ifBlank { "Manual diagnostic snapshot captured from Settings" }
        return runCatching {
            val report = writeReportToDisk(
                context = ctx,
                severity = ReportSeverity.MANUAL,
                thread = Thread.currentThread(),
                throwable = null,
                customTitle = "Manual Diagnostic Snapshot",
                customMessage = summaryNote,
                markPendingPrompt = false
            )
            pruneOldReports(ctx)
            report
        }.onFailure {
            Log.w(TAG, "Unable to create manual diagnostic snapshot", it)
        }.getOrNull()
    }

    /**
     * Returns the newest unacknowledged fatal crash report if one occurred in a previous session.
     */
    fun getPendingFatalCrash(context: Context): CrashReport? {
        return runCatching {
            val dir = getCrashDir(context)
            val marker = File(dir, PENDING_PROMPT_FILE)
            if (!marker.exists()) return null
            val pendingId = marker.readText(Charsets.UTF_8).trim()
            if (pendingId.isBlank()) {
                marker.delete()
                return null
            }
            val file = dir.listFiles()?.firstOrNull { it.isFile && it.name.contains(pendingId) }
            if (file == null) {
                marker.delete()
                return null
            }
            parseReportFile(file)
        }.getOrNull()
    }

    /**
     * Marks the post-crash recovery prompt as acknowledged (the report stays saved in Settings).
     */
    fun acknowledgePendingCrash(context: Context) {
        runCatching {
            val marker = File(getCrashDir(context), PENDING_PROMPT_FILE)
            if (marker.exists()) marker.delete()
        }
    }

    /**
     * Lists all stored diagnostic and crash reports, sorted newest first.
     */
    fun listReports(context: Context): List<CrashReportSummary> {
        return runCatching {
            val dir = getCrashDir(context)
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("purebit_") && it.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?.mapNotNull { file -> parseReportFile(file)?.summary }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    /**
     * Loads the complete text and file handle for a stored report by file name.
     */
    fun loadReport(context: Context, fileName: String): CrashReport? {
        return runCatching {
            val safeName = File(fileName).name
            val file = File(getCrashDir(context), safeName)
            if (!file.exists() || !file.isFile) return null
            parseReportFile(file)
        }.getOrNull()
    }

    /**
     * Deletes a single stored report by file name.
     */
    fun deleteReport(context: Context, fileName: String) {
        runCatching {
            val safeName = File(fileName).name
            val dir = getCrashDir(context)
            val file = File(dir, safeName)
            if (file.exists()) file.delete()
            val marker = File(dir, PENDING_PROMPT_FILE)
            if (marker.exists()) {
                val pendingId = marker.readText(Charsets.UTF_8).trim()
                if (pendingId.isNotBlank() && safeName.contains(pendingId)) {
                    marker.delete()
                }
            }
        }
    }

    /**
     * Deletes all stored crash and diagnostic reports.
     */
    fun clearAllReports(context: Context) {
        runCatching {
            val dir = getCrashDir(context)
            dir.listFiles()?.forEach { file ->
                if (file.isFile) file.delete()
            }
        }
    }

    private fun handleUncaughtException(thread: Thread, throwable: Throwable) {
        if (isHandlingCrash.compareAndSet(false, true)) {
            try {
                val ctx = appContext
                if (ctx != null) {
                    writeReportToDisk(
                        context = ctx,
                        severity = ReportSeverity.FATAL,
                        thread = thread,
                        throwable = throwable,
                        customTitle = null,
                        customMessage = null,
                        markPendingPrompt = true
                    )
                    pruneOldReports(ctx)
                }
            } catch (secondary: Throwable) {
                Log.e(TAG, "Secondary error while writing crash report", secondary)
            }
        }

        // Delegate to Android's default handler so OS teardown completes cleanly without ANR
        val previous = previousHandler
        if (previous != null) {
            previous.uncaughtException(thread, throwable)
        } else {
            android.os.Process.killProcess(android.os.Process.myPid())
            kotlin.system.exitProcess(10)
        }
    }

    private fun writeReportToDisk(
        context: Context,
        severity: ReportSeverity,
        thread: Thread,
        throwable: Throwable?,
        customTitle: String?,
        customMessage: String?,
        markPendingPrompt: Boolean
    ): CrashReport {
        val nowMs = System.currentTimeMillis()
        val reportId = UUID.randomUUID().toString().substring(0, 8).uppercase(Locale.US)
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val fileName = "purebit_${severity.tag.lowercase(Locale.US)}_${fileStamp}_$reportId.txt"

        val rootCause = throwable?.let { findRootCause(it) }
        val exceptionTitle = sanitizeDiagnosticText(
            customTitle
                ?: rootCause?.javaClass?.simpleName
                ?: throwable?.javaClass?.simpleName
                ?: "UnknownException"
        )
        val messagePreview = sanitizeDiagnosticText(
            customMessage
                ?: rootCause?.localizedMessage
                ?: throwable?.localizedMessage
                ?: "No exception message provided"
        )
            .replace('\n', ' ')
            .trim()
            .take(220)

        val content = buildReportContent(
            context = context,
            reportId = reportId,
            severity = severity,
            timestampMs = nowMs,
            thread = thread,
            throwable = throwable,
            exceptionTitle = exceptionTitle,
            messagePreview = messagePreview
        )

        val dir = getCrashDir(context)
        val targetFile = File(dir, fileName)
        val tempFile = File(dir, "$fileName.tmp")

        FileOutputStream(tempFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tempFile.renameTo(targetFile)) {
            targetFile.writeText(content, Charsets.UTF_8)
            tempFile.delete()
        }

        if (markPendingPrompt) {
            val marker = File(dir, PENDING_PROMPT_FILE)
            FileOutputStream(marker).use { fos ->
                fos.write(reportId.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        }

        val summary = CrashReportSummary(
            id = reportId,
            fileName = fileName,
            severity = severity,
            timestampMs = nowMs,
            formattedTime = formatDisplayTime(nowMs),
            exceptionTitle = exceptionTitle,
            messagePreview = messagePreview,
            threadName = thread.name,
            fileSizeBytes = targetFile.length()
        )
        return CrashReport(summary = summary, fullContent = content, file = targetFile)
    }

    private fun buildReportContent(
        context: Context,
        reportId: String,
        severity: ReportSeverity,
        timestampMs: Long,
        thread: Thread,
        throwable: Throwable?,
        exceptionTitle: String,
        messagePreview: String
    ): String {
        val localIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date(timestampMs))
        val utcIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(timestampMs))

        val isMainThread = runCatching { thread === Looper.getMainLooper().thread }.getOrDefault(false)
        val runtime = Runtime.getRuntime()
        val usedHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
        val maxHeapMb = runtime.maxMemory() / (1024L * 1024L)

        val memSummary = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            val availMb = info.availMem / (1024L * 1024L)
            val totalMb = info.totalMem / (1024L * 1024L)
            "System RAM: ${availMb}MB free / ${totalMb}MB total (lowMemory=${info.lowMemory})"
        }.getOrDefault("System RAM: unavailable")

        val liveSnapshot = runCatching { liveContextProvider?.invoke().orEmpty() }.getOrDefault(emptyMap())
        val breadcrumbSnapshot = synchronized(breadcrumbLock) { breadcrumbs.toList() }

        return buildString {
            appendLine("======================================================================")
            appendLine("PUREBIT DIAGNOSTIC REPORT")
            appendLine("======================================================================")
            appendLine("REPORT_ID: $reportId")
            appendLine("SEVERITY: ${severity.tag}")
            appendLine("TIMESTAMP_MS: $timestampMs")
            appendLine("LOCAL_TIME: $localIso")
            appendLine("UTC_TIME: $utcIso")
            appendLine("EXCEPTION_TITLE: $exceptionTitle")
            appendLine("SUMMARY: $messagePreview")
            appendLine("THREAD: ${thread.name} (id=${thread.id}, main=$isMainThread, state=${thread.state})")
            appendLine()
            appendLine("--- APP & BUILD ---")
            appendLine("App Name: PureBit")
            appendLine("Package: ${BuildConfig.APPLICATION_ID}")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
            appendLine("Developer Contact: $DEVELOPER_EMAIL")
            appendLine()
            appendLine("--- DEVICE & OS ---")
            appendLine("Manufacturer / Brand: ${Build.MANUFACTURER} / ${Build.BRAND}")
            appendLine("Model / Device: ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                appendLine("Security Patch: ${Build.VERSION.SECURITY_PATCH}")
            }
            appendLine("Build Display: ${Build.DISPLAY}")
            appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("JVM Heap: ${usedHeapMb}MB used / ${maxHeapMb}MB max")
            appendLine(memSummary)
            appendLine()

            if (liveSnapshot.isNotEmpty()) {
                appendLine("--- LIVE AUDIO ENGINE & PLAYBACK CONTEXT ---")
                liveSnapshot.forEach { (key, value) ->
                    appendLine("$key: ${sanitizeDiagnosticText(value)}")
                }
                appendLine()
            }

            if (breadcrumbSnapshot.isNotEmpty()) {
                appendLine("--- FLIGHT RECORDER BREADCRUMBS (LATEST ${breadcrumbSnapshot.size}) ---")
                breadcrumbSnapshot.forEach { line -> appendLine(sanitizeDiagnosticText(line)) }
                appendLine()
            }

            if (throwable != null) {
                appendLine("--- STACK TRACE ---")
                val sw = StringWriter()
                PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
                append(sanitizeDiagnosticText(sw.toString()))
            } else {
                appendLine("--- DIAGNOSTIC NOTE ---")
                appendLine("No fatal exception occurred. Snapshot generated for live troubleshooting.")
            }
            appendLine("======================================================================")
        }
    }

    private fun parseReportFile(file: File): CrashReport? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val headerLines = text.lineSequence().take(20).toList()

        fun field(prefix: String): String? =
            headerLines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()

        val id = field("REPORT_ID:") ?: file.nameWithoutExtension.takeLast(8)
        val severityTag = field("SEVERITY:") ?: "FATAL"
        val severity = ReportSeverity.entries.firstOrNull { it.tag == severityTag } ?: ReportSeverity.FATAL
        val timestampMs = field("TIMESTAMP_MS:")?.toLongOrNull() ?: file.lastModified()
        val title = field("EXCEPTION_TITLE:") ?: "Diagnostic Report"
        val summaryMsg = field("SUMMARY:") ?: "Tap to inspect full stack trace"
        val threadRaw = field("THREAD:") ?: "unknown"
        val threadName = threadRaw.substringBefore(" (").ifBlank { "unknown" }

        return CrashReport(
            summary = CrashReportSummary(
                id = id,
                fileName = file.name,
                severity = severity,
                timestampMs = timestampMs,
                formattedTime = formatDisplayTime(timestampMs),
                exceptionTitle = title,
                messagePreview = summaryMsg,
                threadName = threadName,
                fileSizeBytes = file.length()
            ),
            fullContent = text,
            file = file
        )
    }

    private fun pruneOldReports(context: Context) {
        val dir = getCrashDir(context)
        val reports = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("purebit_") && it.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (reports.size > MAX_STORED_REPORTS) {
            reports.drop(MAX_STORED_REPORTS).forEach { old -> runCatching { old.delete() } }
        }
    }

    private fun getCrashDir(context: Context): File {
        val dir = File(context.filesDir, CRASH_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun findRootCause(throwable: Throwable): Throwable {
        var current = throwable
        var depth = 0
        while (current.cause != null && current.cause !== current && depth < 12) {
            current = current.cause!!
            depth++
        }
        return current
    }

    private fun formatDisplayTime(timestampMs: Long): String =
        SimpleDateFormat("dd MMM yyyy · HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

    private fun formatClockTime(timestampMs: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
}
