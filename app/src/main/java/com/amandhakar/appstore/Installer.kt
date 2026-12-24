package com.amandhakar.appstore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The downloaded file is not the one GitHub says was released. */
class ChecksumException : IOException("The downloaded file doesn't match its checksum, so it was not installed.")

object Installer {

    private val _results = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Messages about finished (or failed) installs, for showing to the user. */
    val results: SharedFlow<String> = _results

    internal fun report(message: String) {
        _results.tryEmit(message)
    }

    /** Whether the store is on screen. Android only lets it open the confirm screen by itself when it is. */
    @Volatile
    var storeVisible = false

    /** A session waiting for Android's answer: whether it asked to skip the confirm screen, and whether Android showed it anyway. */
    private class Waiting(
        val result: CompletableDeferred<InstallResult>,
        val silent: Boolean,
        /** The app's name, for messages and the "tap to install" notification. */
        val label: String,
        /** Whether an AI agent started it. */
        val byAgent: Boolean,
        /** The package being installed, so its notification is replaced rather than added to. */
        val packageName: String?,
        /** Called when Android asks the person to confirm. */
        val onConfirm: () -> Unit,
    ) {
        @Volatile var askedUser = false

        /** Android's confirm screen, kept so it can be opened again. */
        @Volatile var confirm: Intent? = null
    }

    // Install sessions waiting for Android's answer, so a caller can wait for it.
    private val waiting = ConcurrentHashMap<Int, Waiting>()

    /** Called when Android finishes (or gives up on) an install session. */
    internal fun finished(sessionId: Int, result: InstallResult) {
        waiting.remove(sessionId)?.result?.complete(result)
    }

    /**
     * Called when Android wants the person to confirm a session. Android won't open its confirm
     * screen for a store that is in the background, so then (and always for an agent's install) it
     * is also offered as a notification. It is kept too, for the row's Install button.
     */
    internal fun askedUser(context: Context, sessionId: Int, confirm: Intent) {
        val w = waiting[sessionId] ?: return
        w.askedUser = true
        w.confirm = confirm
        if (w.byAgent || !storeVisible) {
            AgentInstallNotice.show(context, w.packageName, sessionId, w.label, confirm, w.byAgent)
        }
        w.onConfirm()
    }

    /** Opens Android's confirm screen again for the store's own install of [packageName]. */
    fun showConfirm(context: Context, packageName: String) {
        val confirm = waiting.values.firstOrNull { it.packageName == packageName && !it.byAgent }?.confirm ?: return
        try {
            context.startActivity(confirm)
        } catch (e: RuntimeException) {
            report("Android couldn't open its install screen. Cancel, then try again.")
        }
    }

    /** Drops the sessions still waiting for [packageName], so nothing installs from them later. */
    fun abandon(context: Context, packageName: String, byAgent: Boolean) {
        waiting.filterValues { it.packageName == packageName && it.byAgent == byAgent }.keys.forEach { sessionId ->
            waiting.remove(sessionId)
            AgentInstallNotice.cancel(context, packageName, sessionId)
            try {
                context.packageManager.packageInstaller.abandonSession(sessionId)
            } catch (e: RuntimeException) {
                // Already finished or gone: nothing left to drop.
            }
        }
    }

    /** The app name of a session still waiting, else null. */
    internal fun label(sessionId: Int): String? = waiting[sessionId]?.label

    /** The package of an install session still waiting, else null. */
    internal fun noticePackage(sessionId: Int): String? = waiting[sessionId]?.packageName

    /** True when a failed session was the phone refusing the request to skip the confirm screen. */
    internal fun silentRefused(sessionId: Int, aborted: Boolean, message: String?): Boolean {
        val w = waiting[sessionId] ?: return false
        return SilentUpdates.isRefusal(w.silent, w.askedUser, aborted, message)
    }

    /**
     * Downloads the APK, reporting how many bytes are done of how many ([total] is 0 when the size
     * isn't known). Cancelling the caller stops the download and deletes the partly downloaded file.
     * When [expectedSha256] is a valid SHA-256 the file must match it, otherwise it is deleted and
     * [ChecksumException] is thrown. With none (an older release GitHub gave no checksum for) the
     * file is not checked.
     */
    suspend fun download(
        context: Context,
        url: String,
        expectedSha256: String = "",
        fileName: String,
        onProgress: (done: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, fileName)
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (conn.responseCode !in 200..299) {
                throw GitHubException("${conn.responseCode}: download failed")
            }
            val total = maxOf(conn.contentLengthLong, 0L)
            onProgress(0, total)
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        ensureActive() // stops here when the download is cancelled
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        } catch (e: Exception) {
            file.delete() // cancelled or failed: never leave half a file behind
            throw e
        } finally {
            conn.disconnect()
        }
        val expected = Checksums.normalise(expectedSha256)
        if (expected.isNotEmpty() && !Checksums.matches(expected, Checksums.hex(digest.digest()))) {
            file.delete()
            throw ChecksumException()
        }
        file
    }

    /**
     * Hands the APK to Android, waits for the answer and says how it ended. With the experimental
     * silent updates setting on (Android 12+), the store first asks Android to skip its confirmation
     * screen, which Android allows only for updates of apps the store installed (and for the store
     * updating itself); everything else still gets Android's confirmation.
     * Some phones (Xiaomi's HyperOS among them) refuse that request outright and abort the
     * install, even after the person confirms. Then the install runs again the normal way, and the
     * setting is switched off.
     *
     * [packageName] is the app the APK should be. Android then refuses an APK of another app.
     * [label] is the app's name. With [allowSilent] false, Android's confirm screen is always shown,
     * whatever the setting says. [onConfirm] runs when Android asks the person to confirm.
     */
    suspend fun installResult(
        context: Context,
        apk: File,
        packageName: String,
        label: String,
        allowSilent: Boolean = true,
        byAgent: Boolean = false,
        onConfirm: () -> Unit = {},
    ): InstallResult {
        val silent = allowSilent && SilentUpdates.shouldTry(context)
        val first = commit(context, apk, packageName, label, silent, byAgent, onConfirm).await()
        if (first.outcome != InstallOutcome.SilentRefused) return first
        SilentUpdates.markRefused(context)
        return commit(context, apk, packageName, label, silent = false, byAgent = byAgent, onConfirm = onConfirm).await()
    }

    private suspend fun commit(
        context: Context,
        apk: File,
        packageName: String,
        label: String,
        silent: Boolean,
        byAgent: Boolean,
        onConfirm: () -> Unit,
    ): Deferred<InstallResult> = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (packageName.isNotBlank()) params.setAppPackageName(packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            // Skipping needs UPDATE_PACKAGES_WITHOUT_USER_ACTION in the manifest. When Android won't
            // allow it, it still asks, through STATUS_PENDING_USER_ACTION below.
            params.setRequireUserAction(
                if (silent) {
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                } else {
                    PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                },
            )
        }
        val sessionId = installer.createSession(params)
        // Registered before committing, so a quick answer can't be missed.
        val result = CompletableDeferred<InstallResult>()
        waiting[sessionId] =
            Waiting(result, silent && Build.VERSION.SDK_INT >= 31, label, byAgent, packageName, onConfirm)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("app.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val intent = Intent(context, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                // The system adds the result extras, so the intent must be mutable.
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
        result
    }
}

/** How one install session ended. */
enum class InstallOutcome { Installed, Cancelled, Failed, SilentRefused }

/** [reason] is set when [outcome] is Failed: why, in plain words. */
data class InstallResult(val outcome: InstallOutcome, val reason: String? = null)

/** Why Android didn't install something. Free of Android calls so it can be unit tested. */
object InstallText {
    fun failure(status: Int, message: String?): String = when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT ->
            "It's signed with a different key from the installed copy. Uninstall that one first."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage. Free some space, then retry."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This app doesn't work on this phone."
        PackageInstaller.STATUS_FAILURE_INVALID -> "Android says the downloaded file isn't a valid app."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Something on this phone blocked the install."
        else -> {
            val detail = message?.takeIf { it.isNotBlank() } ?: "code $status"
            "Android couldn't install it ($detail)."
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Installer.askedUser(context, sessionId, confirm)
                try {
                    context.startActivity(confirm)
                } catch (e: RuntimeException) {
                    // The row's Install button and the notification still offer it.
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val label = Installer.label(sessionId)
                AgentInstallNotice.cancel(context, Installer.noticePackage(sessionId), sessionId)
                if (label != null) Installer.report("$label installed")
                Installer.finished(sessionId, InstallResult(InstallOutcome.Installed))
            }
            else -> {
                // No label: a session the store already dropped, so there is nothing to tell.
                val label = Installer.label(sessionId) ?: return
                AgentInstallNotice.cancel(context, Installer.noticePackage(sessionId), sessionId)
                val aborted = status == PackageInstaller.STATUS_FAILURE_ABORTED
                when {
                    // The phone refused to skip the confirm screen; the store tries again the normal way.
                    Installer.silentRefused(sessionId, aborted, message) ->
                        Installer.finished(sessionId, InstallResult(InstallOutcome.SilentRefused))
                    aborted -> {
                        Installer.report("$label: install cancelled")
                        Installer.finished(sessionId, InstallResult(InstallOutcome.Cancelled))
                    }
                    else -> {
                        val reason = InstallText.failure(status, message)
                        Installer.report("Couldn't install $label. $reason")
                        Installer.finished(sessionId, InstallResult(InstallOutcome.Failed, reason))
                    }
                }
            }
        }
    }
}
