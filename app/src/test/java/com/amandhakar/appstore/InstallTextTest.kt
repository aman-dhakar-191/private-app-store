package com.amandhakar.appstore

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Test

class InstallTextTest {
    @Test fun knownFailuresAreSaidInPlainWords() = assertEquals(
        "Not enough storage. Free some space, then retry.",
        InstallText.failure(PackageInstaller.STATUS_FAILURE_STORAGE, "INSTALL_FAILED_INSUFFICIENT_STORAGE"),
    )

    @Test fun otherFailuresKeepAndroidsDetail() = assertEquals(
        "Android couldn't install it (INSTALL_FAILED_X).",
        InstallText.failure(PackageInstaller.STATUS_FAILURE, "INSTALL_FAILED_X"),
    )

    @Test fun aFailureWithNoMessageShowsTheCode() = assertEquals(
        "Android couldn't install it (code 1).",
        InstallText.failure(PackageInstaller.STATUS_FAILURE, null),
    )
}
