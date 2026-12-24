package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleasePagesTest {
    private val full = List(ReleasePages.SIZE) { "v" }

    @Test fun readsOnUntilEnough() {
        val asked = mutableListOf<Int>()
        val all = ReleasePages.until<String>({ "stable" in it }) { page ->
            asked += page
            if (page == 2) listOf("stable") else full
        }
        assertEquals(listOf(1, 2), asked)
        assertEquals(ReleasePages.SIZE + 1, all.size)
    }

    @Test fun stopsAtAShortPage() {
        var asked = 0
        ReleasePages.until<String>({ false }) { asked++; listOf("v") }
        assertEquals(1, asked)
    }

    @Test fun givesUpAfterFivePages() {
        var asked = 0
        ReleasePages.until<String>({ false }) { asked++; full }
        assertEquals(5, asked)
    }
}
