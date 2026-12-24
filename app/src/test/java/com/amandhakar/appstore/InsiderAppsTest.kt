package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Test

class InsiderAppsTest {

    private val apps = listOf(
        CatalogApp("Notes", "a.notes", "o/notes", ""),
        CatalogApp("Gallery", "a.gallery", "o/gallery", "", insider = true),
    )

    @Test
    fun insiderAppsAreHiddenWhileTheSwitchIsOff() {
        assertEquals(listOf("Notes"), InsiderApps.visible(apps, shown = false) { it.insider }.map { it.name })
    }

    @Test
    fun everyAppShowsWhenTheSwitchIsOn() {
        assertEquals(listOf("Notes", "Gallery"), InsiderApps.visible(apps, shown = true) { it.insider }.map { it.name })
    }
}
