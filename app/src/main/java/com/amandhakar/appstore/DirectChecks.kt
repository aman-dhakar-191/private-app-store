package com.amandhakar.appstore

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/**
 * A JSON value as text, with a missing value and JSON null both read as "". Android's
 * JSONObject.optString turns null into the word "null", which is how a GitHub release with no notes
 * ("body": null) used to show "null" under an update.
 */
fun jsonText(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    else -> value.toString().takeIf { it != "null" } ?: ""
}

/** [jsonText] of [key]. */
fun JSONObject.text(key: String): String = jsonText(opt(key))

/**
 * Releases found by asking GitHub about one app directly (the app page's check, or an agent asking about one
 * app). The release index can lag behind GitHub, so a newer direct answer is kept for a day and used by every
 * reader of the app list: the screen, the background check and the agent tools. Saved on the phone, so the
 * agent tools see what the screen saw.
 */
object DirectChecks {
    /** How long a direct answer is used over the index. By then the index has long caught up. */
    const val KEEP_MS = 24 * 60 * 60 * 1000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("direct-checks", Context.MODE_PRIVATE)

    /** Saves what GitHub said about [app] just now. No release (or none with an APK) clears the saved answer. */
    fun save(ctx: Context, app: CatalogApp, release: Release?, now: Long = System.currentTimeMillis()) {
        val key = indexKey(app)
        val edit = prefs(ctx).edit()
        if (release == null) {
            edit.remove(key)
        } else {
            edit.putString(
                key,
                JSONObject()
                    .put("at", now)
                    .put("tag", release.tag)
                    .put("version", release.version)
                    .put("notes", release.notes)
                    .put("apkUrl", release.apkUrl)
                    .put("apkSize", release.apkSize)
                    .put("sha256", release.sha256)
                    .toString(),
            )
        }
        edit.apply()
    }

    /** The saved direct answers younger than [KEEP_MS], by [indexKey]. */
    fun load(ctx: Context, now: Long = System.currentTimeMillis()): Map<String, Release> =
        prefs(ctx).all.mapNotNull { (key, value) ->
            val json = try {
                JSONObject(value as? String ?: return@mapNotNull null)
            } catch (e: JSONException) {
                return@mapNotNull null
            }
            if (!fresh(json.optLong("at"), now)) return@mapNotNull null
            val version = json.text("version").ifEmpty { return@mapNotNull null }
            val apkUrl = json.text("apkUrl").ifEmpty { return@mapNotNull null }
            key to Release(
                tag = json.text("tag"),
                version = version,
                notes = json.text("notes"),
                apkUrl = apkUrl,
                apkSize = json.optLong("apkSize"),
                sha256 = Checksums.normalise(json.text("sha256")),
            )
        }.toMap()

    /** [items] with [load] applied. */
    fun apply(ctx: Context, items: List<AppItem>): List<AppItem> = ReleaseMerge.apply(items, load(ctx))

    fun fresh(savedAt: Long, now: Long): Boolean = savedAt in (now - KEEP_MS)..now
}

/** Picks between what the release index says and what GitHub said directly. Free of Android calls for tests. */
object ReleaseMerge {
    /** [direct] when it is newer than [listed] (or [listed] has none), else [listed]. */
    fun newer(listed: Release?, direct: Release?): Release? =
        if (direct != null && (listed == null || compareVersions(direct.version, listed.version) > 0)) direct else listed

    /** Each item with its direct answer from [checks] (by [indexKey]) where that is newer. */
    fun apply(items: List<AppItem>, checks: Map<String, Release>): List<AppItem> =
        if (checks.isEmpty()) {
            items
        } else {
            items.map { item ->
                val best = newer(item.release, checks[indexKey(item.app)])
                if (best === item.release) item else item.copy(release = best)
            }
        }
}
