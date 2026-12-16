package com.amandhakar.appstore.agent

import android.content.Context
import com.amandhakar.appstore.AppItem
import com.amandhakar.appstore.LoadedApps
import com.amandhakar.appstore.BuildConfig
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
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * The store's tools for AI agents (Agent Tools SDK). Read only: agents can see which apps there are, what is
 * installed and which updates are waiting, but can't install anything. Off until the user turns on
 * "AI agents" in About, and each agent app must also be allowed once from a notification.
 */
class StoreAgentTools : AgentToolService() {

    override fun isEnabled(): Boolean = AgentSettings.tools(this)

    override fun eventsEnabled(): Boolean = AgentSettings.tools(this) && AgentSettings.events(this)

    override fun instructions(): String =
        "Read the user's private app store: the apps in it, the versions installed on this phone, waiting updates " +
            "and release notes. Read only; installing happens in the store app."

    override fun tools(): List<AgentTool> = listOf(listApps, appDetails, storeUpdate)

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
            "download size and the latest release notes.",
        inputSchema = schema {
            string("name", "The app's name, or part of it", required = true)
        },
    ) { args ->
        val q = args.optString("name").trim().lowercase()
        if (q.isEmpty()) return@AgentTool ToolResult.error("name is empty")
        val loaded = apps()
        val items = loaded.items
        val found = items.firstOrNull { it.app.name.lowercase() == q }
            ?: items.filter { it.app.name.lowercase().contains(q) || it.app.packageName.lowercase().contains(q) }
                .let { if (it.size == 1) it.first() else null }
            ?: return@AgentTool ToolResult.error(
                "No single app matches \"$q\". Apps: " + items.joinToString { it.app.name },
            )
        val out = summary(found).put("description", found.app.description)
        loaded.notice?.let { out.put("note", it) }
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
