package com.example.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.example.BuildConfig

/**
 * Handles developer email delivery, .txt attachment sharing via FileProvider, and clipboard copy
 * with graceful MIUI/Android fallbacks so sending a report never fails or throws ActivityNotFoundException.
 */
object CrashReportSharer {

    private const val MAX_INLINE_BODY_CHARS = 4_500

    /**
     * Opens the user's email app pre-filled with the developer address, descriptive subject,
     * readable summary in the body, AND the complete untruncated .txt report attached via FileProvider.
     */
    fun sendToDeveloperEmail(context: Context, report: CrashReport): Boolean {
        val subject = buildEmailSubject(report)
        val body = buildEmailBody(report)
        val attachmentUri = resolveAttachmentUri(context, report)

        // Tier 1: Email-only selector with .txt attachment (keeps chooser limited to email apps like Gmail/Mi Mail)
        if (attachmentUri != null) {
            val emailSelector = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
            }
            val emailWithAttachment = Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(CrashReportManager.DEVELOPER_EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
                putExtra(Intent.EXTRA_STREAM, attachmentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("PureBit Crash Report", attachmentUri)
                selector = emailSelector
            }
            if (tryStartActivity(context, emailWithAttachment)) {
                return true
            }
        }

        // Tier 2: Direct mailto: fallback (works even if OEM mail client rejects selector + attachment)
        val mailtoFallback = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(CrashReportManager.DEVELOPER_EMAIL)}")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(CrashReportManager.DEVELOPER_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        if (tryStartActivity(context, mailtoFallback)) {
            return true
        }

        // Tier 3: Universal share sheet fallback so the user can pick any mail/messaging app
        return shareReportFile(context, report)
    }

    /**
     * Opens Android's standard share sheet with the full .txt report attached (for Drive, Telegram, GitHub, etc.).
     */
    fun shareReportFile(context: Context, report: CrashReport): Boolean {
        val subject = buildEmailSubject(report)
        val body = buildEmailBody(report)
        val attachmentUri = resolveAttachmentUri(context, report)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(CrashReportManager.DEVELOPER_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            if (attachmentUri != null) {
                putExtra(Intent.EXTRA_STREAM, attachmentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("PureBit Crash Report", attachmentUri)
            }
        }
        val chooser = Intent.createChooser(shareIntent, "Send PureBit Diagnostic Report")
        return tryStartActivity(context, chooser)
    }

    /**
     * Copies the full untruncated diagnostic report to the clipboard for pasting into chat or GitHub Issues.
     */
    fun copyReportToClipboard(context: Context, report: CrashReport): Boolean {
        return runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(
                "PureBit Report ${report.summary.id}",
                report.fullContent
            )
            clipboard.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }

    private fun resolveAttachmentUri(context: Context, report: CrashReport): Uri? {
        if (!report.file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                report.file
            )
        }.getOrNull()
    }

    private fun buildEmailSubject(report: CrashReport): String {
        val tag = when (report.summary.severity) {
            ReportSeverity.FATAL -> "Crash"
            ReportSeverity.NON_FATAL -> "Error"
            ReportSeverity.MANUAL -> "Bug Report"
        }
        return "[PureBit v${BuildConfig.VERSION_NAME} $tag] ${report.summary.exceptionTitle} — ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    private fun buildEmailBody(report: CrashReport): String {
        val trimmedContent = if (report.fullContent.length > MAX_INLINE_BODY_CHARS) {
            report.fullContent.take(MAX_INLINE_BODY_CHARS) +
                "\n\n... [Truncated in email body — full log is attached as ${report.summary.fileName}]"
        } else {
            report.fullContent
        }

        return buildString {
            appendLine("Hi PureBit Developer,")
            appendLine()
            appendLine("What I was doing when this happened (optional):")
            appendLine("[Type a short note here if helpful]")
            appendLine()
            appendLine("Attached file: ${report.summary.fileName}")
            appendLine()
            append(trimmedContent)
        }
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
