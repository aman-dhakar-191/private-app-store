package com.amandhakar.appstore.agent

import android.content.Context
import com.amandhakar.appstore.AppItem
import com.amandhakar.appstore.LoadedApps
import com.amandhakar.appstore.BuildConfig
import com.amandhakar.appstore.DirectChecks
import com.amandhakar.appstore.GitHub
import com.amandhakar.appstore.ReleaseMerge
import com.amandhakar.appstore.text
import com.amandhakar.appstore.Store
import io.github.amandhakar.agenttools.AgentEvents
import io.github.amandhakar.agenttools.AgentTool
import io.github.amandhakar.agenttools.AgentToolService
import io.github.amandhakar.agenttools.ToolResult
import io.github.amandhakar.agenttools.schema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * The store's tools for AI agents (Agent Tools SDK). Agents can see which apps there are, what is installed
 * and which updates are waiting, and can start an update with install_update: it downloads the update and
 * opens Android's install screen, so nothing installs until the person taps Install there. Off until the
 * user turns on "AI agents" in About, and each agent app must also be allowed once from a notification.
 */
class StoreAgentTools : AgentToolService() {

    override fun isEnabled(): Boolean = AgentSettings.tools(this)

    override fun eventsEnabled(): Boolean = AgentSettings.tools(this) && AgentSettings.events(this)

    override fun instructions(): String =
        "Read the user's private app store: the apps in it, the versions installed on this phone, waiting updates " +
            "and release notes. install_update downloads an app's update and opens Android's install screen; " +
            "the user still taps Install there, so nothing installs without them."

    override fun tools(): List<AgentTool> = listOf(listApps, appDetails, storeUpdate, installUpdate)

    // Live checks run here, so one that outlasts LIVE_WAIT_MS still finishes and saves its answer for next time.
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [block] run against GitHub, or null when it takes longer than [LIVE_WAIT_MS]. A slow check carries on in
     * [background] and saves its answer for next time.
     */
    private suspend fun <T> live(block: suspend () -> T): Result<T>? {
        val job = background.async { block() }
        return withTimeoutOrNull(LIVE_WAIT_MS) {
            try {
                Result.success(job.await())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun why(r: Result<*>?) =
        if (r == null) "GitHub didn't answer within ${LIVE_WAIT_MS / 1000} seconds" else "GitHub couldn't be reached"

    /** The apps from GitHub if it answers in time, else the list saved at the last check. */
    private suspend fun apps(): LoadedApps {
        val fresh = live { Store.loadApps(applicationContext) }
        fresh?.getOrNull()?.let { return it }
        Store.savedApps(this)?.let { return it.copy(notice = "Showing versions saved at the store's last check: ${why(fresh)}.") }
        throw IOException("${why(fresh)}, and the store has no saved list yet. Try again in a minute.")
    }

    /**
     * [item] with its latest release asked of GitHub directly, the same check the app's page in the store runs,
     * so an agent sees the same version as the screen even while the release index lags. The answer is saved for
     * the list, the screen and later calls. When GitHub doesn't answer in time, [item] as the list has it, with
     * a note saying so.
     */
    private suspend fun checkDirectly(item: AppItem): Pair<AppItem, String?> {
        val ctx = applicationContext
        val direct = live {
            GitHub.releaseFor(item.app).also { DirectChecks.save(ctx, item.app, it) }
        }
        val release = direct?.getOrNull()
        return if (direct != null && direct.isSuccess) {
            item.copy(release = ReleaseMerge.newer(item.release, release)) to null
        } else {
            item to "Couldn't check ${item.app.name} on GitHub directly (${why(direct)}), so its latest version is from the store's list."
        }
    }

    /** The notes that aren't null, joined, or null when there are none. */
    private fun note(vararg notes: String?): String? = notes.filterNotNull().takeIf { it.isNotEmpty() }?.joinToString(" ")

    private val listApps = AgentTool(
        name = "list_apps",
        title = "List apps and updates",
        description = "Lists the apps in the store with the version installed on this phone, the latest released " +
            "version, and whether an update is waiting. Set updates_only to list only apps with an update.",
        inputSchema = schema {
            boolean("updates_only", "Only apps with an update waiting (default false)")
        },
    ) { args ->
        val loaded = apps()
        val only = args.optBoolean("updates_only", false)
        val list = JSONArray()
        loaded.items.filter { !only || it.updateAvailable }.sortedBy { it.app.name.lowercase() }.forEach { list.put(summary(it)) }
        val out = JSONObject().put("apps", list)
            .put("updates", loaded.items.count { it.updateAvailable })
        loaded.notice?.let { out.put("note", it) }
        ToolResult.json(out)
    }

    private val appDetails = AgentTool(
        name = "app_details",
        title = "App details and release notes",
        description = "Details of one app in the store, found by name: description, installed and latest version, " +
            "download size and the latest release notes. Asks GitHub about the app directly, like the app's page in " +
            "the store, so the latest version matches what the store shows.",
        inputSchema = schema {
            string("name", "The app's name, or part of it", required = true)
        },
    ) { args ->
        val q = args.text("name").trim().lowercase()
        if (q.isEmpty()) return@AgentTool ToolResult.error("name is empty")
        val loaded = apps()
        val items = loaded.items
        val match = AppMatch.find(items, q, { it.app.name }, { it.app.packageName })
            ?: return@AgentTool ToolResult.error(
                "No single app matches \"$q\". Apps: " + items.joinToString { it.app.name },
            )
        val (found, checkNote) = checkDirectly(match)
        val out = summary(found).put("description", found.app.description)
        note(loaded.notice, checkNote)?.let { out.put("note", it) }
        found.release?.let { r ->
            out.put("releaseTag", r.tag)
            out.put("downloadMB", Math.round(r.apkSize / 1048576.0 * 10) / 10.0)
            out.put("releaseNotes", r.notes.take(3000))
        }
        ToolResult.json(out)
    }

    private val storeUpdate = AgentTool(
        name = "store_update",
        title = "Check the store itself",
        description = "Whether a newer version of the store app itself is out.",
    ) { _ ->
        val fresh = live { Store.storeUpdate(applicationContext) }
        var note: String? = null
        val r = when {
            fresh != null && fresh.isSuccess -> fresh.getOrNull()
            Store.hasSavedIndex(this) -> {
                note = "Checked against the list saved at the store's last check: ${why(fresh)}."
                Store.savedStoreUpdate(this)
            }
            else -> return@AgentTool ToolResult.error("${why(fresh)}, and the store has no saved list yet. Try again in a minute.")
        }
        val out = JSONObject().put("installed", BuildConfig.VERSION_NAME).put("updateAvailable", r != null)
        note?.let { out.put("note", it) }
        r?.let { out.put("latest", it.version).put("releaseNotes", it.notes.take(3000)) }
        ToolResult.json(out)
    }

    private val installUpdate = AgentTool(
        name = "install_update",
        title = "Update an app",
        description = "Downloads the waiting update of one app in the store, the same way the store's Update button " +
            "does, with its progress (percentage and size) in one notification on the phone, and opens Android's " +
            "install screen. The user must tap Install there, so nothing installs " +
            "without them; if Android can't open the screen from the background, a \"Tap to install\" " +
            "notification opens it. Waits up to 40 seconds: a bigger download answers \"downloading\", so call " +
            "again with the same app to check. Statuses: no_update, downloading, installer_opened, installed, " +
            "cancelled, timed_out, failed. Can't update the store app itself (open the store for that).",
        inputSchema = schema {
            string("app", "The app's name (or part of it) or its package name", required = true)
        },
        readOnly = false,
    ) { args ->
        val q = args.text("app").trim().lowercase()
        if (q.isEmpty()) return@AgentTool ToolResult.error("app is empty")
        val ctx = applicationContext
        val loaded = apps()
        val items = loaded.items
        val match = AppMatch.find(items, q, { it.app.name }, { it.app.packageName })
            ?: return@AgentTool ToolResult.error(
                "No single app matches \"$q\". Apps: " + items.joinToString { it.app.name } +
                    ". To update the store itself, the user opens the store app.",
            )
        val (found, checkNote) = checkDirectly(match)
        val notice = note(loaded.notice, checkNote)
        val pkg = found.app.packageName
        val notifications = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

        // One already going for this app: say where it's up to rather than starting another.
        AgentInstalls.current(pkg)?.takeIf { it.state.active }?.let {
            return@AgentTool ToolResult.json(AgentInstallText.json(it, notifications).put("alreadyStarted", true))
        }
        val release = found.release
        if (found.installedVersion == null) {
            return@AgentTool ToolResult.error("${found.app.name} isn't installed on this phone. Installing new apps happens in the store app.")
        }
        if (release == null || !found.updateAvailable) {
            val out = JSONObject().put("status", "no_update").put("name", found.app.name).put("package", pkg)
                .put("installed", found.installedVersion).put("latest", release?.version ?: JSONObject.NULL)
                .put("message", "${found.app.name} is up to date.")
            // Report how the last update an agent started ended, if it's for this version.
            AgentInstalls.current(pkg)?.takeIf { it.version == found.installedVersion }?.let {
                out.put("lastAgentUpdate", AgentInstallText.json(it, notifications).getString("status"))
            }
            notice?.let { out.put("note", it) }
            return@AgentTool ToolResult.json(out)
        }
        if (!found.compatible) {
            return@AgentTool ToolResult.error(
                "${found.app.name} ${release.version} needs Android ${com.amandhakar.appstore.Store.androidVersionName(found.app.minSdk)} or newer, which this phone doesn't have.",
            )
        }
        AgentInstalls.start(ctx, found.app.name, pkg, release)
        // Wait a little, so a small update can answer with the install screen already open.
        withTimeoutOrNull(START_WAIT_MS) {
            while (AgentInstalls.current(pkg)?.state is AgentInstallState.Downloading) delay(500)
        }
        val now = AgentInstalls.current(pkg) ?: return@AgentTool ToolResult.error("The update didn't start. Try again.")
        val out = AgentInstallText.json(now, notifications)
        notice?.let { out.put("note", it) }
        if (now.state is AgentInstallState.Failed) ToolResult.error(out.getString("message")) else ToolResult.json(out)
    }

    private fun summary(it: AppItem): JSONObject = JSONObject()
        .put("name", it.app.name)
        .put("package", it.app.packageName)
        .put("installed", it.installedVersion ?: JSONObject.NULL)
        .put("latest", it.release?.version ?: JSONObject.NULL)
        .put("updateAvailable", it.updateAvailable)
        .put("experimental", it.app.experimental)
        .put("compatible", it.compatible)

    companion object {
        /** How long a tool waits on GitHub before answering from the saved list. */
        const val LIVE_WAIT_MS = 5_000L

        /** How long install_update waits for its download before answering "downloading". */
        const val START_WAIT_MS = 40_000L

        /** Records that updates were found, for agent apps, when the user has turned that on. */
        fun recordUpdates(ctx: Context, updates: List<Pair<String, String>>) {
            if (updates.isEmpty() || !AgentSettings.tools(ctx) || !AgentSettings.events(ctx)) return
            val title = if (updates.size == 1) {
                "Update available: ${updates[0].first} ${updates[0].second}"
            } else {
                "${updates.size} updates available: " + updates.joinToString { "${it.first} ${it.second}" }
            }
            val list = JSONArray()
            updates.forEach { (name, version) -> list.put(JSONObject().put("name", name).put("version", version)) }
            AgentEvents.record(ctx, "updates_available", title, JSONObject().put("updates", list))
        }
    }
}

/** Finds one app by exact name, else the only app whose name or package contains [q] (lowercase). */
object AppMatch {
    fun <T> find(items: List<T>, q: String, name: (T) -> String, pkg: (T) -> String): T? =
        items.firstOrNull { name(it).lowercase() == q || pkg(it).lowercase() == q }
            ?: items.filter { name(it).lowercase().contains(q) || pkg(it).lowercase().contains(q) }
                .let { if (it.size == 1) it.first() else null }
}

/** The store's switches for AI agents. Both off by default. */
object AgentSettings {
    private fun p(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)
    fun tools(ctx: Context) = p(ctx).getBoolean("tools", false)
    fun events(ctx: Context) = p(ctx).getBoolean("events", false)
    fun setTools(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("tools", on).apply()
    fun setEvents(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean("events", on).apply()
        if (!on) AgentEvents.clear(ctx)
    }
}
