package com.amandhakar.appstore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ResumableDownloadTest {
    private val bytes = ByteArray(1000) { (it % 251).toByte() }

    /** Serves [data] from [from], breaking off after [breakAfter] bytes. */
    private class Fake(
        private val code: Int,
        private val data: ByteArray,
        private val from: Int,
        private val breakAfter: Int,
    ) : HttpURLConnection(URL("http://test.invalid/app.apk")) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String): String? = when {
            name.equals("content-length", ignoreCase = true) -> (data.size - from).toString()
            name.equals("content-range", ignoreCase = true) && code == 206 -> "bytes $from-${data.size - 1}/${data.size}"
            else -> null
        }

        override fun getInputStream(): InputStream = object : InputStream() {
            private var sent = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (from + sent >= data.size) return -1
                if (sent >= breakAfter) throw IOException("Software caused connection abort")
                val n = minOf(len, 100, breakAfter - sent, data.size - from - sent)
                System.arraycopy(data, from + sent, b, off, n)
                sent += n
                return n
            }
        }
    }

    private fun run(open: (Long) -> HttpURLConnection): Pair<ByteArray, ByteArray> {
        val file = File.createTempFile("download", ".apk")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            runBlocking { ResumableDownload.fetch("u", file, digest, { _, _ -> }, { _, from -> open(from) }, {}) }
            return file.readBytes() to digest.digest()
        } finally {
            file.delete()
        }
    }

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    @Test fun aDroppedConnectionCarriesOnWhereItStopped() {
        val asked = mutableListOf<Long>()
        val (saved, hash) = run { from ->
            asked += from
            Fake(if (from == 0L) 200 else 206, bytes, from.toInt(), breakAfter = 300)
        }
        assertEquals(listOf(0L, 300L, 600L, 900L), asked)
        assertArrayEquals(bytes, saved)
        assertArrayEquals(sha(bytes), hash)
    }

    @Test fun aServerThatSendsItAllAgainStartsOver() {
        var tries = 0
        val (saved, hash) = run { Fake(200, bytes, 0, breakAfter = if (tries++ == 0) 300 else bytes.size) }
        assertArrayEquals(bytes, saved)
        assertArrayEquals(sha(bytes), hash)
    }

    @Test fun itGivesUpWhenNothingNewArrives() {
        var tries = 0
        assertThrows(IOException::class.java) {
            run { tries++; Fake(200, bytes, 0, breakAfter = 0) }
        }
        assertEquals(ResumableDownload.MAX_FAILURES + 1, tries)
    }

    @Test fun aMissingFileIsNotTriedAgain() {
        var tries = 0
        assertThrows(GitHubException::class.java) { run { tries++; Fake(404, bytes, 0, breakAfter = 0) } }
        assertEquals(1, tries)
    }

    @Test fun readsTheRangeHeader() {
        assertEquals(100L to 200L, ResumableDownload.range("bytes 100-199/200"))
        assertEquals(null, ResumableDownload.range(null))
    }

    @Test fun theNoticeAddsUpSeveralDownloads() {
        assertEquals(
            DownloadNoticeText.Notice("Downloading Pinpoint", 5, 10),
            DownloadNoticeText.of(listOf(Triple("Pinpoint", 5L, 10L))),
        )
        assertEquals(
            DownloadNoticeText.Notice("Downloading 2 apps", 6, 0),
            DownloadNoticeText.of(listOf(Triple("a", 5L, 10L), Triple("b", 1L, 0L))),
        )
    }
}
