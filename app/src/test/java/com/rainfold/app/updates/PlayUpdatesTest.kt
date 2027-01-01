package com.rainfold.app.updates

import android.os.Looper
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.InstallErrorCode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayUpdatesTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun onlyInstallingStoreDeterminesVisibility() {
        val packages = shadowOf(app.packageManager)
        packages.setInstallSourceInfo(app.packageName, "com.android.vending", "ru.vk.store")
        assertFalse(app.installedFromPlay())
        packages.setInstallSourceInfo(app.packageName, "other", "com.android.vending")
        assertTrue(app.installedFromPlay())
    }

    @Suppress("DEPRECATION")
    @Test
    @Config(sdk = [26])
    fun legacyInstallerAndSideload() {
        assertFalse(app.installedFromPlay())
        app.packageManager.setInstallerPackageName(app.packageName, "com.android.vending")
        assertTrue(app.installedFromPlay())
    }

    @Test
    fun availableUpdate() {
        assertEquals(UpdateStatus.AVAILABLE, check { setUpdateAvailable(5) })
    }

    @Test
    fun noUpdate() {
        assertEquals(UpdateStatus.CURRENT, check { setUpdateNotAvailable() })
    }

    @Test
    fun storeFailureIsNotReportedAsCurrent() {
        assertEquals(UpdateStatus.FAILED, check { setInstallErrorCode(InstallErrorCode.ERROR_API_NOT_AVAILABLE) })
    }

    private fun check(configure: FakeAppUpdateManager.() -> Unit) = runBlocking {
        val fake = FakeAppUpdateManager(app).apply(configure)
        val result = async(start = CoroutineStart.UNDISPATCHED) { checkPlayUpdate(app) { fake } }
        shadowOf(Looper.getMainLooper()).idle()
        result.await()
    }
}