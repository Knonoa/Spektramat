package com.spektra.latent

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/**
 * The version and the kind of the package this code is installed in. `core` is
 * a library and has no `BuildConfig` of its own: [init] reads them from the
 * package manager, and the application class calls it before anything else runs.
 */
object AppInfo {
    var versionName: String = ""
        private set
    var versionCode: Long = 0L
        private set

    /** A debuggable build: it offers the demo camera and imports the files pushed into its inbox. */
    var debug: Boolean = false
        private set

    fun init(context: Context) {
        val app = context.applicationContext ?: context
        debug = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        runCatching {
            val pm = app.packageManager
            val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getPackageInfo(app.packageName, 0)
            versionName = info.versionName.orEmpty()
            versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        }
    }
}
