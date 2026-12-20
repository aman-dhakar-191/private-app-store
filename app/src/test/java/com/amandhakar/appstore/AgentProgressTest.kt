package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProgressTextTest {
    @Test fun aKnownSizeShowsDoneOfTotalAndAPercentage() {
        assertEquals("3.2 of 7.4 MB \u00b7 43%", AgentProgressText.progress(3_200_000, 7_400_000))
        assertEquals(43, AgentProgressText.percent(3_200_000, 7_400_000))
        assertEquals("43%", AgentProgressText.chip(3_200_000, 7_400_000))
    }

    @Test fun anUnknownSizeShowsTheBytesSoFarAndNoPercentage() {
        assertNull(AgentProgressText.percent(3_200_000, 0))
        assertEquals("3.2 MB", AgentProgressText.progress(3_200_000, 0))
        assertEquals("3.2 MB", AgentProgressText.chip(3_200_000, 0))
    }

    @Test fun nothingYetSaysItIsStarting() {
        assertEquals("Starting download\u2026", AgentProgressText.progress(0, 0))
        assertEquals("0.0 of 7.4 MB \u00b7 0%", AgentProgressText.progress(0, 7_400_000))
    }

    @Test fun thePercentageStaysWithin0And100() {
        assertEquals(100, AgentProgressText.percent(8_000_000, 7_400_000))
        assertEquals(0, AgentProgressText.percent(-1, 7_400_000))
    }

    @Test fun titlesNameTheAppAndVersion() {
        assertEquals("Downloading Chronix 0.5.0", AgentProgressText.downloadingTitle("Chronix", "0.5.0"))
        assertEquals("Downloaded Chronix 0.5.0", AgentProgressText.downloadedTitle("Chronix", "0.5.0"))
        assertEquals("Couldn't download Chronix 0.5.0", AgentProgressText.failedTitle("Chronix", "0.5.0"))
    }

    @Test fun downloadedSaysTheSizeAndWhatComesNext() {
        assertEquals("7.4 MB \u00b7 Opening Android's install screen", AgentProgressText.downloadedText(7_400_000))
        assertEquals("Opening Android's install screen", AgentProgressText.downloadedText(0))
    }
}

class ProgressThrottleTest {
    private val total = 10_000_000L

    @Test fun theFirstUpdateAlwaysPosts() {
        assertTrue(ProgressThrottle().shouldPost(1_000, 0, total))
    }

    @Test fun updatesInsideTheIntervalAreSkipped() {
        val t = ProgressThrottle(750)
        assertTrue(t.shouldPost(1_000, 0, total))
        assertFalse(t.shouldPost(1_200, 2_000_000, total))
        assertFalse(t.shouldPost(1_749, 3_000_000, total))
        assertTrue(t.shouldPost(1_750, 3_000_000, total))
    }

    @Test fun theSamePercentageIsNotPostedAgain() {
        val t = ProgressThrottle(750)
        assertTrue(t.shouldPost(0, 1_000_000, total))
        // 10% then 10.5%: same whole percentage, so nothing to change even after a long wait.
        assertFalse(t.shouldPost(5_000, 1_050_000, total))
    }

    @Test fun reaching100PercentPostsAtOnceButOnlyOnce() {
        val t = ProgressThrottle(750)
        assertTrue(t.shouldPost(1_000, 9_000_000, total))
        assertTrue(t.shouldPost(1_010, total, total))
        assertFalse(t.shouldPost(5_000, total, total))
    }

    @Test fun anUnknownSizePostsWhenTheBytesMoveAndTheIntervalHasPassed() {
        val t = ProgressThrottle(750)
        assertTrue(t.shouldPost(0, 64_000, 0))
        assertFalse(t.shouldPost(100, 128_000, 0))
        assertTrue(t.shouldPost(800, 192_000, 0))
        assertFalse(t.shouldPost(2_000, 192_000, 0))
    }

    @Test fun aStreamOfSmallReadsPostsAboutOncePerInterval() {
        val t = ProgressThrottle(750)
        var posts = 0
        // 10 MB in 64 KB reads over 10 seconds.
        var done = 0L
        var now = 0L
        while (done < total) {
            done = minOf(total, done + 65_536)
            now += 65
            if (t.shouldPost(now, done, total)) posts++
        }
        assertTrue("posted $posts times", posts in 10..16)
    }
}
