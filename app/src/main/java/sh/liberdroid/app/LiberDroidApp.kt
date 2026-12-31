// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.app.Application
import com.google.android.material.color.DynamicColors

/** Applies Material You dynamic colours (wallpaper-based on Android 12+). */
class LiberDroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
