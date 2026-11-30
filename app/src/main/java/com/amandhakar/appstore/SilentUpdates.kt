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
    fun hint(sdk: Int, qualifies: Boolean, phoneRefuses: Boolean = false): String? = when {
        sdk < 31 -> null
        phoneRefuses -> "This phone asks you to confirm every update"
        qualifies -> "Updates install without asking"
        else -> "Another app installed this one, so Android asks once on the next update"
    }

    /**
     * Xiaomi's MIUI and HyperOS abort a session that asks to skip the confirm screen when it comes
     * from an installer they don't allow ("Permission denied"), even after the person confirms.
     */
    fun refusesOnBrand(manufacturer: String?, brand: String?): Boolean =
        listOf(manufacturer, brand).any { it != null && it.lowercase() in XIAOMI_BRANDS }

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

    /** Whether the store should ask Android to skip the confirm screen on this phone. */
    fun shouldTry(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 && !phoneRefuses(context)

    /** True when this phone is known not to allow skipping the confirm screen. */
    fun phoneRefuses(context: Context): Boolean =
        refusesOnBrand(Build.MANUFACTURER, Build.BRAND) ||
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_REFUSED, false)

    /** Remembers that this phone refused, so later installs go the normal way straight away. */
    fun markRefused(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_REFUSED, true).apply()
    }

    private val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")
    private const val PREFS = "installer"
    private const val KEY_REFUSED = "silent_refused"

    fun qualifies(context: Context, pkg: String): Boolean {
        val sdk = Build.VERSION.SDK_INT
        if (sdk < 31 || phoneRefuses(context)) return false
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
