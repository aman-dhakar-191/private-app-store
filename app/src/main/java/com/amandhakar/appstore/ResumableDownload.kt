package com.amandhakar.appstore

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The phone couldn't write the file. Trying again wouldn't help. */
class StorageException(cause: IOException) : IOException("Couldn't save the download. Free some space, then retry.", cause)

/**
 * Downloads a file, and when the connection drops asks for the rest of it (an HTTP Range request)
 * instead of failing. It gives up after [MAX_FAILURES] tries in a row that add nothing. Free of
 * Android calls so it can be unit tested.
 */
object ResumableDownload {
    const val MAX_FAILURES = 6

    /** 1, 2, 4, 8, 15, then 30 seconds. */
    fun pauseMillis(failure: Int): Long = longArrayOf(1, 2, 4, 8, 15, 30)[(failure - 1).coerceIn(0, 5)] * 1000

    /** Where a "bytes 100-199/200" answer starts, and the whole file's size; null when it isn't that. */
    fun range(header: String?): Pair<Long, Long>? {
        val match = Regex("""bytes (\d+)-\d+/(\d+|\*)""").find(header ?: return null) ?: return null
        val (start, total) = match.destructured
        return start.toLong() to (total.toLongOrNull() ?: 0L)
    }

    fun connect(url: String, from: Long): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept-Encoding", "identity") // byte counts must be the file's own
        if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
        return conn
    }

    /** Writes [url] to [file], feeding every byte of the finished file to [digest] exactly once. */
    suspend fun fetch(
        url: String,
        file: File,
        digest: MessageDigest,
        onProgress: (done: Long, total: Long) -> Unit,
        open: (url: String, from: Long) -> HttpURLConnection = ::connect,
        pause: suspend (Long) -> Unit = { delay(it) },
    ) {
        var done = 0L
        var total = 0L
        var best = 0L
        var failures = 0

        fun startOver() {
            done = 0
            digest.reset()
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            var conn: HttpURLConnection? = null
            try {
                conn = open(url, done)
                val code = conn.responseCode
                val part = if (code == 206) range(conn.getHeaderField("Content-Range")) else null
                when {
                    done > 0 && part != null && part.first == done ->
                        total = if (part.second > 0) part.second else done + maxOf(conn.contentLengthLong, 0L)
                    code == 200 -> { // the first request, or a server that won't send just the rest
                        startOver()
                        total = maxOf(conn.contentLengthLong, 0L)
                    }
                    code == 206 || code == 416 -> {
                        startOver()
                        throw IOException("$code: the server sent the wrong part")
                    }
                    code == 429 || code >= 500 -> throw IOException("$code: download failed")
                    else -> throw GitHubException("$code: download failed")
                }
                onProgress(done, total)
                conn.inputStream.use { input ->
                    writing { FileOutputStream(file, done > 0) }.use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive() // stops here when the download is cancelled
                            val n = input.read(buffer)
                            if (n < 0) break
                            writing { output.write(buffer, 0, n) }
                            digest.update(buffer, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (total > 0 && done < total) throw IOException("The connection closed early")
                return
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is GitHubException || e is StorageException) throw e
                failures = if (done > best) 1 else failures + 1
                best = maxOf(best, done)
                if (failures > MAX_FAILURES) throw e
                pause(pauseMillis(failures))
            } finally {
                conn?.disconnect()
            }
        }
    }

    private inline fun <T> writing(block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            throw StorageException(e)
        }
}
