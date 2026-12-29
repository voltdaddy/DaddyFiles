package org.daddyfiles.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What a user can send when something went wrong. Nothing is ever sent by itself. */
object Report {
    private fun fault(context: Context) = File(context.filesDir, "fault.txt")

    /** A fault leaves a few lines behind. Says whether there was one since the last start. */
    fun watch(app: Application): Boolean {
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { fault(app).writeText(plain(e.stackTraceToString()).take(6000)) }
            usual?.uncaughtException(thread, e)
        }
        val prefs = app.getSharedPreferences("report", Context.MODE_PRIVATE)
        val last = maxOf(fault(app).lastModified(), exits(app).maxOfOrNull { it.timestamp } ?: 0)
        val before = prefs.getLong("told", -1)
        prefs.edit().putLong("told", last).apply()
        return before >= 0 && last > before
    }

    /** What Android wrote down, also about faults inside the Rust part, which end the app without a word. */
    private fun exits(context: Context): List<ApplicationExitInfo> = if (Build.VERSION.SDK_INT < 30) emptyList() else runCatching {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 20)
            .filter { it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_ANR }
    }.getOrDefault(emptyList())

    /** Without names of files and folders: those are nobody's business. */
    fun plain(text: String) = text.replace(Regex("(content://|file://|/storage/|/data/|/sdcard/)[^\\n:)]*"), "(a path)")

    private fun text(context: Context): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val ended = exits(context).take(5).joinToString("\n") { e ->
            val what = if (Build.VERSION.SDK_INT < 30) "" else when (e.reason) { ApplicationExitInfo.REASON_ANR -> "did not answer"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "fault in the core"; else -> "fault" }
            "${time.format(Date(e.timestamp))} $what: ${plain(e.description.orEmpty()).take(300)}"
        }
        return "DaddyFiles ${BuildConfig.VERSION_NAME} for Android\nAndroid ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n\n" +
            "Ended by itself:\n${ended.ifEmpty { "never" }}\n\nLast fault:\n${runCatching { fault(context).readText() }.getOrDefault("none")}\n\nWhat happened:\n"
    }

    /** The user sees the text and chooses where it goes. */
    fun send(context: Context) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "DaddyFiles: a problem").putExtra(Intent.EXTRA_TEXT, text(context))
        runCatching { context.startActivity(Intent.createChooser(send, "Send the report with")) }.onFailure { Model.note = "No app on this phone can send it" }
    }
}
