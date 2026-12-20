package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseMergeTest {
    private fun release(version: String) = Release(tag = "v$version", version = version, notes = "", apkUrl = "u", apkSize = 1)

    private val chronix = CatalogApp(
        name = "Chronix", packageName = "dev.noctan.chronix", repo = "o/Chronix", description = "",
        prerelease = true, tagPrefix = "companion-v", experimental = true,
    )
    private val inspector = CatalogApp(
        name = "Titan Watch Inspector", packageName = "dev.noctan.titanwatch", repo = "o/Chronix", description = "",
        prerelease = true, tagPrefix = "inspector-v", experimental = true,
    )
    private val plain = CatalogApp(name = "Lumora", packageName = "com.aman.lumora", repo = "o/Lumora", description = "")

    @Test fun aNewerDirectReleaseWins() {
        assertEquals("0.2.0", ReleaseMerge.newer(release("0.1.0"), release("0.2.0"))?.version)
    }

    @Test fun anOlderOrEqualDirectReleaseKeepsTheIndexOne() {
        val listed = release("0.2.0")
        assertSame(listed, ReleaseMerge.newer(listed, release("0.1.0")))
        assertSame(listed, ReleaseMerge.newer(listed, release("0.2.0")))
    }

    @Test fun aDirectReleaseFillsInWhenTheIndexHasNone() {
        assertEquals("0.2.0", ReleaseMerge.newer(null, release("0.2.0"))?.version)
        assertNull(ReleaseMerge.newer(null, null))
    }

    @Test fun noDirectReleaseKeepsTheIndexOne() {
        val listed = release("1.0.0")
        assertSame(listed, ReleaseMerge.newer(listed, null))
    }

    // The bug: the screen showed Chronix 0.2.0 from the app page's direct check while the agent tools,
    // reading only the release index, still said 0.1.0. Both now read the same saved direct answers.
    @Test fun aPrereleaseAppPicksUpItsDirectAnswerByTagPrefix() {
        val items = listOf(
            AppItem(chronix, release("0.1.0"), "0.1.0"),
            AppItem(inspector, release("0.1.0"), null),
            AppItem(plain, release("1.31.0"), "1.31.0"),
        )
        val merged = ReleaseMerge.apply(items, mapOf(indexKey(chronix) to release("0.2.0")))
        assertEquals("0.2.0", merged[0].release?.version)
        assertTrue(merged[0].updateAvailable)
        // Same repo, other tag prefix: untouched.
        assertEquals("0.1.0", merged[1].release?.version)
        assertSame(items[2], merged[2])
    }

    @Test fun aPlainAppsDirectAnswerIsFoundByRepo() {
        val items = listOf(AppItem(plain, release("1.30.0"), "1.30.0"))
        val merged = ReleaseMerge.apply(items, mapOf("o/Lumora" to release("1.31.0")))
        assertEquals("1.31.0", merged[0].release?.version)
    }

    @Test fun anAnswerIsKeptForADay() {
        val now = 10 * DirectChecks.KEEP_MS
        assertTrue(DirectChecks.fresh(now, now))
        assertTrue(DirectChecks.fresh(now - DirectChecks.KEEP_MS, now))
        assertFalse(DirectChecks.fresh(now - DirectChecks.KEEP_MS - 1, now))
        // Saved "in the future" (the clock was moved back): not trusted.
        assertFalse(DirectChecks.fresh(now + 1, now))
    }
}

class JsonTextTest {
    /** Stands in for JSONObject.NULL, whose toString() is "null". */
    private val jsonNull = object {
        override fun toString() = "null"
    }

    @Test fun aMissingValueIsEmpty() {
        assertEquals("", jsonText(null))
    }

    // A GitHub release with no notes has "body": null. Android's optString made that the word "null",
    // which showed under the update row.
    @Test fun jsonNullIsEmptyNotTheWordNull() {
        assertEquals("", jsonText(jsonNull))
    }

    @Test fun textIsKeptAsItIs() {
        assertEquals("Fixes the crash.", jsonText("Fixes the crash."))
        assertEquals("null", jsonText("null"))
        assertEquals("", jsonText(""))
    }

    @Test fun otherValuesAreTheirText() {
        assertEquals("26", jsonText(26))
    }
}
