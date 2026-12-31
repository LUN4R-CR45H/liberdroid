// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.app.Application
import com.google.android.material.color.DynamicColors
import java.io.File

/** Applies Material You dynamic colours (wallpaper-based on Android 12+). */
class LiberDroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        installCrashLogger()
    }

    /** Appends uncaught exceptions to qemu.log so they show up in View QEMU log. */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                File(filesDir, "qemu.log").appendText(
                    "\n--- CRASH in ${thread.name}: $error\n" + error.stackTraceToString() + "\n"
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
