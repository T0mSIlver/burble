package dev.silver.burble

import android.app.ApplicationExitInfo
import android.net.Uri
import android.os.Build
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A bug report for a phone we never tested on: versions, the device, why Android last ended
 * Burble's process, and Burble's recent log lines. The user reads it on [dev.silver.burble.ui.ReportScreen] before it goes anywhere; app
 * names in the log stay out unless they keep them.
 */
object Report {
    /** Tags whose lines carry no dictated text. S3DBG, debug-only, can include transcripts. */
    private val TAGS = listOf("Dictation", "DictationSession", "Insert", "MicService", "Overlay", "Updater", "OggOpusEncoder", "S3Stream", "Kept")
    private const val MAX_LOG = 4000

    class Draft(val phone: String, val log: String) {
        /** [connection]: how the connection test went, when it has. */
        fun body(keepAppNames: Boolean, connection: String? = null) = buildString {
            append("**What happened**\n\n\n\n**What you expected**\n\n\n\n")
            append("**Phone**\n").append(phone).append('\n')
            if (connection != null) append("**Connection test**\n").append(connection).append("\n\n")
            append("**Log**\n```\n").append(if (keepAppNames) log else redact(log)).append("\n```\n")
        }
    }

    /**
     * Reads logcat, which spawns a process: call it off the main thread. [exits]: why Android
     * ended Burble's process, newest first.
     */
    fun collect(version: String, languages: List<String>, exits: List<ApplicationExitInfo>): Draft {
        val stops = exits.take(MAX_EXITS).joinToString("") { exitLine(it.timestamp, it.reason, it.description) }
        return Draft(phone = buildString {
            append("- Burble ").append(version).append('\n')
            append("- ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("- Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            append("- Languages: ").append(languages.joinToString(", ")).append('\n')
        }, log = stops + recentLog(MAX_LOG - stops.length))
    }

    private const val MAX_EXITS = 5
    /** Android sets no bound on a description; five of these leave most of [MAX_LOG] to logcat. */
    private const val MAX_EXIT_DESCRIPTION = 120
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

    /** A force stop shows as "user requested", and it also turns the accessibility service off. */
    private fun exitLine(timestamp: Long, reason: Int, description: String?) =
        "exit ${STAMP.format(Instant.ofEpochMilli(timestamp))}: ${reasonName(reason)}${description?.let { " (${it.take(MAX_EXIT_DESCRIPTION)})" } ?: ""}\n"

    private fun reasonName(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission change"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user requested"
        ApplicationExitInfo.REASON_FREEZER -> "frozen"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
        else -> "reason $reason"
    }

    fun issueUrl(source: String, body: String): String =
        Uri.parse("$source/issues/new").buildUpon().appendQueryParameter("body", body).build().toString()

    /** Package-like names (com.example.chat) other than Android's, Java's and Burble's own. */
    private val PACKAGE = Regex("""\b[a-z][a-z0-9_]*(?:\.[A-Za-z0-9_]+)+\b""")
    private val KEPT = listOf("android.", "androidx.", "java.", "javax.", "kotlin.", "kotlinx.", "okhttp3.", "okio.", "dev.silver.burble")

    /** Puts `<app>` in place of every app name in [log]. */
    internal fun redact(log: String): String = PACKAGE.replace(log) { m ->
        val name = m.value
        if (KEPT.any { name.startsWith(it) } || name.endsWith(".com")) name else "<app>"
    }

    /** An app reads only its own lines from logcat; the newest that fit the URL win. */
    private fun recentLog(max: Int): String = runCatching {
        val filter = TAGS.map { "$it:D" } + "*:S"
        val p = ProcessBuilder(listOf("logcat", "-d", "-v", "time") + filter).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        if (text.length <= max) text else text.takeLast(max).substringAfter('\n')
    }.getOrElse { "(log unavailable: ${it.message})" }.ifEmpty { "(no lines)" }
}
