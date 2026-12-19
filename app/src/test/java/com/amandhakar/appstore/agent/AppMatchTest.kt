package com.amandhakar.appstore.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppMatchTest {
    private data class A(val name: String, val pkg: String)

    private val apps = listOf(
        A("Contacts", "io.github.amandhakar.contacts"),
        A("Lumora", "io.github.amandhakar.lumora"),
        A("Lumora Lab", "io.github.amandhakar.lumoralab"),
        A("Sonique", "io.github.amandhakar.sonique"),
    )

    private fun find(q: String) = AppMatch.find(apps, q, { it.name }, { it.pkg })?.name

    @Test fun exactNameWinsOverPartialMatches() = assertEquals("Lumora", find("lumora"))

    @Test fun exactPackageWorks() = assertEquals("Lumora Lab", find("io.github.amandhakar.lumoralab"))

    @Test fun oneUniquePartialMatchWorks() = assertEquals("Sonique", find("soni"))

    @Test fun ambiguousPartialMatchFindsNothing() = assertNull(find("lum"))

    @Test fun noMatchFindsNothing() = assertNull(find("reelix"))
}
