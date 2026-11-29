package com.amandhakar.appstore

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether Android will let the store update an installed app without its confirm screen.
 * Android 12+ allows that only when the store is the app's installer of record and, on Android
 * 14+, no other app has claimed its updates. The store updating itself also qualifies.
 * Android can still ask for other reasons (for example an app that targets a very old Android
 * version), so this is a hint, not a promise.
 */
object SilentUpdates {

    /** Free of Android calls so it can be unit tested. */
    fun qualifies(sdk: Int, store: String, pkg: String, installer: String?, updateOwner: String?): Boolean = when {
        sdk < 31 -> false
        pkg == store -> true
        updateOwner != null && updateOwner != store -> false
        else -> installer == store
    }

    /** The line on an installed app's page, or null when there is nothing to say. */
    fun hint(sdk: Int, qualifies: Boolean): String? = when {
        sdk < 31 -> null
        qualifies -> "Updates install without asking"
        else -> "Another app installed this one, so Android asks once on the next update"
    }

    fun qualifies(context: Context, pkg: String): Boolean {
        val sdk = Build.VERSION.SDK_INT
        if (sdk < 31) return false
        return try {
            val source = context.packageManager.getInstallSourceInfo(pkg)
            val owner = if (sdk >= 34) source.updateOwnerPackageName else null
            qualifies(sdk, context.packageName, pkg, source.installingPackageName, owner)
        } catch (e: PackageManager.NameNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}
