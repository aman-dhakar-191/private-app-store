package com.amandhakar.appstore

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Silent updates, an experimental setting (off unless switched on in About). When on, the store
 * asks Android 12+ to skip its confirm screen. Android allows that only when the store is the
 * app's installer of record and, on Android 14+, no other app has claimed its updates; the store
 * updating itself also qualifies. Some phones refuse it outright: Xiaomi's HyperOS aborts the
 * install with "Permission denied". Then the store installs again the normal way and switches the
 * setting off.
 */
object SilentUpdates {

    /** Free of Android calls so it can be unit tested. */
    fun qualifies(sdk: Int, store: String, pkg: String, installer: String?, updateOwner: String?): Boolean = when {
        sdk < 31 -> false
        pkg == store -> true
        updateOwner != null && updateOwner != store -> false
        else -> installer == store
    }

    /** The line on an installed app's page, or null when there is nothing to say (setting off, or Android too old). */
    fun hint(sdk: Int, enabled: Boolean, qualifies: Boolean): String? = when {
        sdk < 31 || !enabled -> null
        qualifies -> "Updates install without asking"
        else -> "Another app installed this one, so Android asks once on the next update"
    }

    /**
     * Whether a failed session that asked to skip the confirm screen was the phone refusing that:
     * an abort with no confirm screen shown (nobody could have cancelled it), or any failure that
     * says permission was denied.
     */
    fun isRefusal(silentRequested: Boolean, askedUser: Boolean, aborted: Boolean, message: String?): Boolean {
        if (!silentRequested) return false
        if (message?.contains("permission denied", ignoreCase = true) == true) return true
        return aborted && !askedUser
    }

    /** Whether this phone can use the setting at all. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 31

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** Whether the store should ask Android to skip the confirm screen for the next install. */
    fun shouldTry(context: Context): Boolean = supported && enabled(context)

    /** The phone refused: the setting goes off, and the person is told why. */
    fun markRefused(context: Context) {
        setEnabled(context, false)
        Installer.report("This phone doesn't allow silent updates, so the setting was switched off")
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

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "installer"
    private const val KEY_ENABLED = "silent_updates"
}
