package com.amandhakar.appstore

import android.content.Context

/**
 * Catalog entries with "audience": "insider" are left out of the app list unless "Show insider apps" is on.
 * The switch is off by default and stays hidden in About until the version number is tapped [TAPS_TO_REVEAL]
 * times. This only tidies the store's screens: the catalog and the releases are public, so it is not security.
 */
object InsiderApps {

    const val TAPS_TO_REVEAL = 7

    private fun prefs(context: Context) = context.getSharedPreferences("insider", Context.MODE_PRIVATE)

    fun shown(context: Context): Boolean = prefs(context).getBoolean("show", false)

    fun setShown(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("show", on).apply()
    }

    /** [all] without the insider ones, unless they are [shown]. Free of Android calls so it can be unit tested. */
    fun <T> visible(all: List<T>, shown: Boolean, insider: (T) -> Boolean): List<T> =
        if (shown) all else all.filterNot(insider)
}
