package com.amandhakar.appstore

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One entry in catalog.json. */
data class CatalogApp(
    val name: String,
    val packageName: String,
    val repo: String,
    val description: String,
    /** Lowest Android API level the app runs on (from "minSdk"); 0 when not given. */
    val minSdk: Int = 0,
    /**
     * True for entries in "prereleaseApps": the app is published as GitHub pre-releases whose tags
     * start with [tagPrefix], instead of as the repo's latest release.
     */
    val prerelease: Boolean = false,
    /**
     * Whether a "prereleaseApps" entry is shown as a test build, with the Pre-release tag. "testBuild": false
     * turns that off for a finished build that is only published as a pre-release to keep it apart.
     */
    val testBuild: Boolean = prerelease,
    val tagPrefix: String = "v",
    /** Optional address (https://...) or path in the store repo of the app's icon. See IconUrls. */
    val icon: String = "",
    /** Optional pictures of the app: https addresses, or paths in the store repo. See IconUrls. */
    val screenshots: List<String> = emptyList(),
    /**
     * From "experimental": true. The app is listed in the Experimental tab instead of Apps, with a
     * warning, and asks for confirmation before its first install. Works in either list.
     */
    val experimental: Boolean = false,
    /** From "audience": "insider". Hidden unless "Show insider apps" is on. See [InsiderApps]. */
    val insider: Boolean = false,
)

/** The latest GitHub release of an app that has an APK attached. */
data class Release(
    val tag: String,
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    /** The APK's SHA-256 as 64 lowercase hex digits, or "" when GitHub gave none (then it isn't checked). */
    val sha256: String = "",
)

class GitHubException(message: String) : IOException(message)

/** Reading a list of releases page by page. Free of Android calls so it can be unit tested. */
object ReleasePages {
    const val SIZE = 100
    private const val MAX = 5

    /** Pages 1, 2, … of [fetch] joined, stopping once [enough], at a short (last) page, or after five. */
    fun <T> until(enough: (List<T>) -> Boolean, fetch: (page: Int) -> List<T>): List<T> {
        val all = mutableListOf<T>()
        for (page in 1..MAX) {
            val next = fetch(page)
            all += next
            if (next.size < SIZE || enough(all)) break
        }
        return all
    }
}

/**
 * index.json from the `index` branch: every catalog app's latest release, written by the
 * "Release index" workflow so phones don't call the GitHub API once per app.
 */
data class ReleaseIndex(val store: Release?, val releases: Map<String, Release?>) {
    /** True when the index lists this app (its release may still be null: no release yet). */
    fun has(app: CatalogApp): Boolean = releases.containsKey(indexKey(app))
    fun release(app: CatalogApp): Release? = releases[indexKey(app)]
}

/** Must match index_key() in scripts/build-index.py. */
fun indexKey(app: CatalogApp): String = if (app.prerelease) "${app.repo}#${app.tagPrefix}" else app.repo

/** A downloaded file, or the copy saved last time with the reason the download failed. */
data class Fetched(val body: String, val error: String?)

object GitHub {

    /**
     * Downloads [url] and saves the body in [saved]. When the download fails, returns the copy saved
     * last time instead, with the error, so the store can still show its list offline or when
     * rate limited. Throws only when there is no saved copy either.
     */
    suspend fun fetchSaved(saved: SharedPreferences, url: String): Fetched = withContext(Dispatchers.IO) {
        try {
            val body = get(url)
            saved.edit().putString(url, body).apply()
            Fetched(body, null)
        } catch (e: IOException) {
            val old = saved.getString(url, null) ?: throw e
            Fetched(old, e.message ?: e.toString())
        }
    }

    /**
     * Reads both lists of catalog.json. Pre-release apps live in their own "prereleaseApps" list so
     * older store versions, which only read "apps", never see them.
     */
    fun parseCatalog(body: String): List<CatalogApp> {
        val json = JSONObject(body)
        return json.catalogList("apps", prerelease = false) + json.catalogList("prereleaseApps", prerelease = true)
    }

    fun parseIndex(body: String): ReleaseIndex {
        val json = JSONObject(body)
        val releases = json.getJSONObject("releases")
        return ReleaseIndex(
            store = json.optJSONObject("store")?.toIndexedRelease(),
            releases = releases.keys().asSequence().associateWith { releases.optJSONObject(it)?.toIndexedRelease() },
        )
    }

    private fun JSONObject.toIndexedRelease() = Release(
        tag = getString("tag"),
        version = getString("version"),
        notes = text("notes"),
        apkUrl = getString("apkUrl"),
        apkSize = optLong("apkSize"),
        sha256 = Checksums.normalise(text("sha256")),
    )

    private fun JSONObject.catalogList(key: String, prerelease: Boolean): List<CatalogApp> =
        (optJSONArray(key) ?: JSONArray()).objects().map { app ->
            CatalogApp(
                name = app.getString("name"),
                packageName = app.getString("package"),
                repo = app.getString("repo"),
                description = app.text("description"),
                minSdk = app.optInt("minSdk", 0),
                prerelease = prerelease,
                testBuild = prerelease && app.optBoolean("testBuild", true),
                tagPrefix = app.text("tagPrefix").ifEmpty { "v" },
                icon = app.text("icon"),
                experimental = app.optBoolean("experimental", false),
                insider = app.text("audience") == "insider",
                screenshots = (app.optJSONArray("screenshots") ?: JSONArray()).let { list ->
                    (0 until list.length()).map { jsonText(list.opt(it)) }.filter { it.isNotBlank() }
                },
            )
        }

    /**
     * The repo's recent releases, newest first as GitHub lists them, read back until [wanted] of them
     * have tags starting with [prefix]. One API call for most repos.
     */
    suspend fun recentReleases(repo: String, prefix: String, wanted: Int): List<RawRelease> = withContext(Dispatchers.IO) {
        releasesUntil(repo) { all -> all.count { it.getString("tag_name").startsWith(prefix) } >= wanted }.map {
            RawRelease(
                tag = it.getString("tag_name"),
                draft = it.optBoolean("draft"),
                prerelease = it.optBoolean("prerelease"),
                publishedAt = it.text("published_at"),
                body = it.text("body"),
            )
        }
    }

    /** The repo's releases, a page at a time until [enough] of them are read. */
    private fun releasesUntil(repo: String, enough: (List<JSONObject>) -> Boolean): List<JSONObject> =
        ReleasePages.until(enough) { page ->
            JSONArray(get("https://api.github.com/repos/$repo/releases?per_page=${ReleasePages.SIZE}&page=$page")).objects()
        }

    suspend fun releaseFor(app: CatalogApp): Release? =
        if (app.prerelease) latestTaggedRelease(app.repo, app.tagPrefix) else latestRelease(app.repo)

    /** Returns null when the repo has no release, or its latest release has no .apk asset. */
    suspend fun latestRelease(repo: String): Release? = withContext(Dispatchers.IO) {
        val body = try {
            get("https://api.github.com/repos/$repo/releases/latest")
        } catch (e: GitHubException) {
            if (e.message?.startsWith("404") == true) return@withContext null
            throw e
        }
        JSONObject(body).toRelease("v")
    }

    /**
     * The highest version among the repo's recent releases (pre-releases included) whose tag starts
     * with [prefix] and that has an .apk attached. A repo that publishes several apps can have many
     * newer releases of another one, so pages are read until one of this app's turns up.
     */
    suspend fun latestTaggedRelease(repo: String, prefix: String): Release? = withContext(Dispatchers.IO) {
        fun matching(all: List<JSONObject>) = all
            .filter { !it.optBoolean("draft") && it.getString("tag_name").startsWith(prefix) }
            .mapNotNull { it.toRelease(prefix) }
        matching(releasesUntil(repo) { matching(it).isNotEmpty() })
            .maxWithOrNull { a, b -> compareVersions(a.version, b.version) }
    }

    private fun JSONObject.toRelease(prefix: String): Release? {
        val apk = getJSONArray("assets").objects()
            .firstOrNull { it.getString("name").endsWith(".apk", ignoreCase = true) }
            ?: return null
        val tag = getString("tag_name")
        return Release(
            tag = tag,
            version = tag.removePrefix(prefix).removePrefix("v"),
            notes = text("body"),
            apkUrl = apk.getString("browser_download_url"),
            apkSize = apk.optLong("size"),
            sha256 = Checksums.normalise(apk.text("digest")),
        )
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            val code = conn.responseCode
            if (code == 403 || code == 429) {
                throw GitHubException("$code: GitHub rate limit reached. Try again in a while.")
            }
            if (code !in 200..299) throw GitHubException("$code: request to $url failed")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}

/**
 * Compares dotted versions numerically ("1.10.0" > "1.9.2"). Non-numeric parts are
 * compared as text, so "1.0.0-beta" and "1.0.0" are still told apart.
 */
fun compareVersions(a: String, b: String): Int {
    val pa = a.split('.', '-', '+')
    val pb = b.split('.', '-', '+')
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrElse(i) { "0" }
        val y = pb.getOrElse(i) { "0" }
        val nx = x.toIntOrNull()
        val ny = y.toIntOrNull()
        val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
        if (c != 0) return c
    }
    return 0
}
