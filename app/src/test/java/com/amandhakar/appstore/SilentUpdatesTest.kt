package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentUpdatesTest {
    private val store = "com.amandhakar.appstore"
    private val app = "io.github.amandhakar.pinpoint"

    @Test fun beforeAndroid12NothingIsSilent() =
        assertFalse(SilentUpdates.qualifies(30, store, app, store, null))

    @Test fun appsTheStoreInstalledQualify() =
        assertTrue(SilentUpdates.qualifies(33, store, app, store, null))

    @Test fun appsAnotherAppInstalledDoNot() =
        assertFalse(SilentUpdates.qualifies(33, store, app, "com.mi.android.globalFileexplorer", null))

    @Test fun unknownInstallerDoesNot() =
        assertFalse(SilentUpdates.qualifies(33, store, app, null, null))

    @Test fun anotherUpdateOwnerBlocksIt() =
        assertFalse(SilentUpdates.qualifies(34, store, app, store, "com.android.vending"))

    @Test fun theStoreAsUpdateOwnerIsFine() =
        assertTrue(SilentUpdates.qualifies(34, store, app, store, store))

    @Test fun theStoreUpdatingItselfQualifies() =
        assertTrue(SilentUpdates.qualifies(33, store, store, "com.mi.android.globalFileexplorer", null))

    @Test fun noHintBeforeAndroid12() = assertNull(SilentUpdates.hint(30, true, false))

    @Test fun noHintWhenTheSettingIsOff() = assertNull(SilentUpdates.hint(35, false, true))

    @Test fun hintWhenItQualifies() =
        assertEquals("Updates install without asking", SilentUpdates.hint(31, true, true))

    @Test fun hintWhenItDoesNot() = assertEquals(
        "Another app installed this one, so Android asks once on the next update",
        SilentUpdates.hint(35, true, false),
    )

    @Test fun permissionDeniedIsARefusal() =
        assertTrue(SilentUpdates.isRefusal(true, true, true, "INSTALL_FAILED_ABORTED: Permission denied"))

    @Test fun anAbortWithNoConfirmScreenIsARefusal() =
        assertTrue(SilentUpdates.isRefusal(true, false, true, null))

    @Test fun cancellingTheConfirmScreenIsNot() =
        assertFalse(SilentUpdates.isRefusal(true, true, true, "INSTALL_FAILED_ABORTED: User rejected permissions"))

    @Test fun aNormalInstallIsNeverARefusal() =
        assertFalse(SilentUpdates.isRefusal(false, false, true, "Permission denied"))

    @Test fun otherFailuresAreNot() =
        assertFalse(SilentUpdates.isRefusal(true, false, false, "INSTALL_FAILED_INSUFFICIENT_STORAGE"))
}
