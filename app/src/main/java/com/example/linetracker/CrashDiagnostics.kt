package com.example.linetracker

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.Date

class LineTrackerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashDiagnostics.install(this)
    }
}

/** Private, bounded error report; stores no screen images. */
internal object CrashDiagnostics {
    private const val FILE_NAME = "LineTracker-errors.txt"
    private const val MAX_BYTES = 128 * 1024
    private var app: Context? = null
    private val lastReport = HashMap<String, Long>()

    fun reportFile(context: Context) = File(context.filesDir, FILE_NAME)

    fun install(context: Context) {
        app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { append("uncaught thread=${thread.name}", Log.getStackTraceString(error)) }
            finally { previous?.uncaughtException(thread, error) }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val prefs = context.getSharedPreferences("crash_history", Context.MODE_PRIVATE)
                val last = prefs.getLong("last_exit_timestamp", 0L)
                val manager = context.getSystemService(ActivityManager::class.java)
                val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
                var newest = last
                for (exit in exits.sortedBy { it.timestamp }) {
                    if (exit.timestamp <= last) continue
                    newest = maxOf(newest, exit.timestamp)
                    val reason = when (exit.reason) {
                        ApplicationExitInfo.REASON_CRASH -> "CRASH"
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
                        ApplicationExitInfo.REASON_ANR -> "ANR"
                        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
                        else -> null
                    }
                    if (reason != null) append("previous_process_exit",
                        "time=${Date(exit.timestamp)} reason=$reason status=${exit.status} description=${exit.description}")
                }
                if (newest > last) prefs.edit().putLong("last_exit_timestamp", newest).apply()
            } catch (e: Exception) {
                Log.w("LineTracker", "Could not read process exit history", e)
            }
        }
    }

    @Synchronized
    fun recoverable(stage: String, error: Throwable) {
        val now = SystemClock.elapsedRealtime()
        val last = lastReport[stage]
        if (last != null && now - last < 5000L) return
        lastReport[stage] = now
        Log.e("LineTracker", stage, error)
        append(stage, Log.getStackTraceString(error))
    }

    @Synchronized
    private fun append(stage: String, detail: String) {
        try {
            val context = app ?: return
            val file = reportFile(context)
            val entry = "\n${Date()} v6.2 API=${Build.VERSION.SDK_INT} $stage\n${detail.take(16000)}\n"
            val bytes = entry.toByteArray(Charsets.UTF_8)
            if (file.length() + bytes.size > MAX_BYTES) {
                val prior = file.readBytes()
                file.writeBytes(prior.copyOfRange(maxOf(0, prior.size - MAX_BYTES / 2), prior.size))
            }
            file.appendBytes(bytes)
        } catch (e: Exception) {
            Log.w("LineTracker", "Could not save error report", e)
        }
    }
}
