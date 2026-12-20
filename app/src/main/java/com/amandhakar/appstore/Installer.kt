package com.amandhakar.appstore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.CancellationException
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

    /** A session waiting for Android's answer: whether it asked to skip the confirm screen, and whether Android showed it anyway. */
    private class Waiting(
        val result: CompletableDeferred<InstallOutcome>,
        val silent: Boolean,
        /** Set for installs an agent started: the app's name, for the "tap to install" notification. */
        val noticeLabel: String?,
        /** The package being installed, so an agent's notification for it is replaced rather than added to. */
        val packageName: String?,
    ) {
        @Volatile var askedUser = false
    }

    // Install sessions waiting for Android's answer, so a caller can wait for it.
    private val waiting = ConcurrentHashMap<Int, Waiting>()

    /** Called when Android finishes (or gives up on) an install session. */
    internal fun finished(sessionId: Int, outcome: InstallOutcome) {
        waiting.remove(sessionId)?.result?.complete(outcome)
    }

    /** Called when Android shows its confirm screen for a session. */
    internal fun askedUser(sessionId: Int) {
        waiting[sessionId]?.askedUser = true
    }

    /**
     * The app name for an install an agent started, else null. Android's confirm screen may not be
     * allowed to open while the store is in the background, so for these it is also offered as a
     * notification.
     */
    internal fun noticeLabel(sessionId: Int): String? = waiting[sessionId]?.noticeLabel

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
        fileName: String = "download.apk",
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
        } catch (e: CancellationException) {
            file.delete()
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
     * Hands the APK to Android and waits for the result: true once Android has installed it, false
     * if it was cancelled or failed. With the experimental silent updates setting on (Android 12+),
     * the store first asks Android to skip its confirmation screen, which Android allows only for
     * updates of apps the store installed (and for the store updating itself); everything else
     * still gets Android's confirmation.
     * Some phones (Xiaomi's HyperOS among them) refuse that request outright and abort the
     * install, even after the person confirms. Then the install runs again the normal way, and the
     * setting is switched off.
     *
     * [packageName] is the app the APK should be. Android then refuses an APK of another app.
     */
    suspend fun install(context: Context, apk: File, packageName: String? = null): Boolean =
        installOutcome(context, apk, packageName) == InstallOutcome.Installed

    /**
     * Like [install], but says how it ended. With [allowSilent] false, Android's confirm screen is
     * always shown, whatever the silent updates setting says. [noticeLabel] (the app's name) marks
     * an install started from outside the store's screens: its confirm screen is also offered as a
     * notification, in case Android won't open it over another app.
     */
    suspend fun installOutcome(
        context: Context,
        apk: File,
        packageName: String? = null,
        allowSilent: Boolean = true,
        noticeLabel: String? = null,
    ): InstallOutcome {
        val silent = allowSilent && SilentUpdates.shouldTry(context)
        val first = commit(context, apk, packageName, silent, noticeLabel).await()
        if (first != InstallOutcome.SilentRefused) return first
        SilentUpdates.markRefused(context)
        return commit(context, apk, packageName, silent = false, noticeLabel = noticeLabel).await()
    }

    private suspend fun commit(
        context: Context,
        apk: File,
        packageName: String?,
        silent: Boolean,
        noticeLabel: String? = null,
    ): Deferred<InstallOutcome> = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (!packageName.isNullOrBlank()) params.setAppPackageName(packageName)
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
        val result = CompletableDeferred<InstallOutcome>()
        waiting[sessionId] = Waiting(result, silent && Build.VERSION.SDK_INT >= 31, noticeLabel, packageName)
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

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                Installer.askedUser(sessionId)
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val label = Installer.noticeLabel(sessionId)
                // An install an agent started: the store is likely in the background, where Android may
                // not let it open the confirm screen, so it is also offered as a notification to tap.
                if (label != null) AgentInstallNotice.show(context, Installer.noticePackage(sessionId), sessionId, label, confirm)
                try {
                    context.startActivity(confirm)
                } catch (e: RuntimeException) {
                    if (label == null) throw e
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AgentInstallNotice.cancel(context, Installer.noticePackage(sessionId), sessionId)
                Installer.report("Installed")
                Installer.finished(sessionId, InstallOutcome.Installed)
            }
            else -> {
                AgentInstallNotice.cancel(context, Installer.noticePackage(sessionId), sessionId)
                val aborted = status == PackageInstaller.STATUS_FAILURE_ABORTED
                when {
                    // The phone refused to skip the confirm screen; the store tries again the normal way.
                    Installer.silentRefused(sessionId, aborted, message) ->
                        Installer.finished(sessionId, InstallOutcome.SilentRefused)
                    aborted -> {
                        Installer.report("Install cancelled")
                        Installer.finished(sessionId, InstallOutcome.Cancelled)
                    }
                    else -> {
                        val hint = if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                            " (the installed copy is signed with a different key; uninstall it first)"
                        } else {
                            ""
                        }
                        Installer.report("Install failed: ${message ?: status}$hint")
                        Installer.finished(sessionId, InstallOutcome.Failed)
                    }
                }
            }
        }
    }
}
