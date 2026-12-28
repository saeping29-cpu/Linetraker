package com.example.linetracker

import android.app.Application
import android.os.Process
import java.io.PrintWriter
import java.io.StringWriter

/** Persists uncaught runtime failures so a tablet-only user can share the cause. */
class LineTrackerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val writer = StringWriter()
                error.printStackTrace(PrintWriter(writer))
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_LAST_CRASH, "thread=${thread.name}\n${writer}")
                    .commit()
            } catch (_: Throwable) {
                // Keep the original crash behavior even if diagnostic storage fails.
            }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    companion object {
        const val PREFS = "runtime_diagnostics"
        const val KEY_LAST_CRASH = "last_uncaught_exception"
    }
}
