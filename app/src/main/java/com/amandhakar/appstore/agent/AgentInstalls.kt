package com.amandhakar.appstore.agent

import android.content.Context
import com.amandhakar.appstore.AgentInstallNotice
import com.amandhakar.appstore.DownloadKeeper
import com.amandhakar.appstore.InstallOutcome
import com.amandhakar.appstore.Installer
import com.amandhakar.appstore.ProgressThrottle
import com.amandhakar.appstore.Release
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** Where an update an agent started is up to. */
sealed interface AgentInstallState {
    data class Downloading(val done: Long, val total: Long) : AgentInstallState

    /** Handed to Android, which shows its install screen (or the "tap to install" notification). */
    data object WaitingForYou : AgentInstallState
    data object Installed : AgentInstallState
    data object Cancelled : AgentInstallState
    data object TimedOut : AgentInstallState
    data class Failed(val reason: String) : AgentInstallState

    val active: Boolean get() = this is Downloading || this == WaitingForYou
}

/** One update an agent started. */
data class AgentInstall(val name: String, val packageName: String, val version: String, val state: AgentInstallState)

/**
 * Updates started by the install_update tool. Each one downloads the release like the store's own
 * Update button, then hands it to Android with its confirm screen always on (silent updates are never
 * used here), so nothing installs until the person taps Install. Kept in memory only.
 */
object AgentInstalls {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val installs = ConcurrentHashMap<String, AgentInstall>()

    /** How long to wait for the person to answer Android's install screen. */
    private const val INSTALL_WAIT_MS = 10 * 60 * 1000L

    fun current(pkg: String): AgentInstall? = installs[pkg]

    /** Starts downloading [release] of [pkg]. Returns false when one is already going for that app. */
    fun start(context: Context, name: String, pkg: String, release: Release): Boolean {
        val ctx = context.applicationContext
        val fresh = AgentInstall(name, pkg, release.version, AgentInstallState.Downloading(0, release.apkSize))
        var started = false
        installs.compute(pkg) { _, old ->
            if (old != null && old.state.active) old else fresh.also { started = true }
        }
        if (!started) return false
        fun set(state: AgentInstallState) {
            installs.computeIfPresent(pkg) { _, it -> if (it.version == release.version) it.copy(state = state) else it }
        }
        scope.launch {
            var apk: File? = null
            // One notification for this update, changed in place as the download goes; see AgentInstallNotice.
            val throttle = ProgressThrottle()
            var size = release.apkSize
            // No name: the agent's own notification below shows the progress.
            val keep = DownloadKeeper.hold(ctx, null)
            try {
                AgentInstallNotice.downloading(ctx, pkg, name, release.version, 0, size)
                apk = Installer.download(ctx, release.apkUrl, release.sha256, fileName = "agent-update-$pkg.apk") { done, total ->
                    if (total > 0) size = total
                    set(AgentInstallState.Downloading(done, size))
                    if (throttle.shouldPost(System.currentTimeMillis(), done, size)) {
                        AgentInstallNotice.downloading(ctx, pkg, name, release.version, done, size)
                    }
                }
                keep.close()
                AgentInstallNotice.downloaded(ctx, pkg, name, release.version, apk.length())
                set(AgentInstallState.WaitingForYou)
                val result = withTimeoutOrNull(INSTALL_WAIT_MS) {
                    Installer.installResult(ctx, apk, pkg, name, allowSilent = false, byAgent = true)
                }
                if (result == null) Installer.abandon(ctx, pkg, byAgent = true)
                set(
                    when (result?.outcome) {
                        InstallOutcome.Installed -> AgentInstallState.Installed
                        InstallOutcome.Cancelled -> AgentInstallState.Cancelled
                        null -> AgentInstallState.TimedOut
                        else -> AgentInstallState.Failed(result?.reason ?: "Android didn't install it.")
                    },
                )
            } catch (e: CancellationException) {
                set(AgentInstallState.Failed("Stopped"))
                if (apk == null) AgentInstallNotice.cancel(ctx, pkg, 0)
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: "Download failed"
                set(AgentInstallState.Failed(reason))
                // A download that failed says so in place of its progress. Once Android has the update, its
                // own screen (and the "Tap to install" notification) report what happens next.
                if (apk == null) {
                    AgentInstallNotice.failed(ctx, pkg, name, release.version, reason)
                } else {
                    AgentInstallNotice.cancel(ctx, pkg, 0)
                }
            } finally {
                keep.close()
                apk?.delete()
            }
        }
        return true
    }
}

/** What install_update answers for an update in progress or done. Free of Android calls so it can be unit tested. */
object AgentInstallText {
    fun json(it: AgentInstall, notificationsAllowed: Boolean): JSONObject {
        val out = JSONObject().put("name", it.name).put("package", it.packageName).put("version", it.version)
        val app = "${it.name} ${it.version}"
        when (val s = it.state) {
            is AgentInstallState.Downloading -> {
                out.put("status", "downloading")
                if (s.total > 0) {
                    out.put("percent", (s.done * 100 / s.total).toInt().coerceIn(0, 100))
                    out.put("totalMB", mb(s.total))
                }
                out.put("downloadedMB", mb(s.done))
                out.put(
                    "message",
                    "Downloading $app. When it's done, Android's install screen opens (or a \"Tap to install\" " +
                        "notification). Call install_update again to check.",
                )
            }
            AgentInstallState.WaitingForYou -> {
                out.put("status", "installer_opened")
                out.put(
                    "message",
                    if (notificationsAllowed) {
                        "Downloaded $app and handed it to Android. Its install screen is open, or waiting as a " +
                            "\"Tap to install the ${it.name} update\" notification. Nothing installs until the user taps Install."
                    } else {
                        "Downloaded $app and handed it to Android. The store's notifications are off, so if Android's " +
                            "install screen didn't open, the user should update it in the store app. Nothing installs " +
                            "until the user taps Install."
                    },
                )
            }
            AgentInstallState.Installed -> out.put("status", "installed").put("message", "$app is installed.")
            AgentInstallState.Cancelled -> out.put("status", "cancelled")
                .put("message", "The user cancelled Android's install screen for $app. Nothing was installed.")
            AgentInstallState.TimedOut -> out.put("status", "timed_out")
                .put("message", "Nobody answered Android's install screen for $app within 10 minutes. Nothing was installed.")
            is AgentInstallState.Failed -> out.put("status", "failed")
                .put("message", "Couldn't update to $app: ${s.reason}")
        }
        return out
    }

    private fun mb(bytes: Long): Double = (bytes / 1_048_576.0 * 10).roundToInt() / 10.0
}
