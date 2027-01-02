package com.rainfold.app.updates

import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.LocaleList
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.InstallErrorCode
import com.rainfold.app.MainActivity
import com.rainfold.app.R
import com.rainfold.app.localization.AppLanguage
import com.rainfold.app.localization.LanguageSettings
import com.rainfold.app.player.PlaybackService
import com.rainfold.app.ui.PlaybackViewModel
import java.lang.reflect.Modifier
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        resetAndroidViewModelFactory()
        PlayUpdateRuntime.reset()
        app.getSharedPreferences(UpdateNoticeLimiter.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        LanguageSettings(app).select(AppLanguage.ENGLISH)
    }

    @After
    fun tearDown() {
        PlayUpdateRuntime.reset()
        resetAndroidViewModelFactory()
    }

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

    @Test
    fun nonPlayInstallCannotTriggerManualCheck() {
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, "other", "ru.vk.store")
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }.appUpdateInfo
            }
        }
        val viewModel = PlaybackViewModel(app)
        viewModel.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(viewModel.updateStatus.value)
        assertEquals(0, requests)
    }

    @Test
    fun activityRecreationPreservesInFlightCheckAndTenSecondDeadline() {
        markInstalledFromPlay()
        val pending = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                pending.task
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            val beforeStart = SystemClock.uptimeMillis()
            viewModel.checkForUpdates()
            val afterStart = SystemClock.uptimeMillis()
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
            assertEquals(1, requests)

            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofSeconds(6))
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)

            controller.recreate()
            val recreatedVm = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            assertEquals(UpdateStatus.CHECKING, recreatedVm.updateStatus.value)
            assertEquals(1, requests)

            // Duplicate manual trigger while checking must not repeat the request or reset the deadline.
            recreatedVm.checkForUpdates()
            assertEquals(1, requests)

            val remainingBeforeOriginalDeadline = beforeStart + UPDATE_CHECK_TIMEOUT_MS - SystemClock.uptimeMillis() - 1L
            assertTrue(remainingBeforeOriginalDeadline > 0L)
            looper.idleFor(Duration.ofMillis(remainingBeforeOriginalDeadline))
            assertEquals(UpdateStatus.CHECKING, recreatedVm.updateStatus.value)

            val remainingToOriginalDeadline = (afterStart + UPDATE_CHECK_TIMEOUT_MS - SystemClock.uptimeMillis()).coerceAtLeast(1L)
            looper.idleFor(Duration.ofMillis(remainingToOriginalDeadline))
            assertEquals(UpdateStatus.FAILED, recreatedVm.updateStatus.value)
            assertEquals(1, requests)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun activityRecreationPreservesResultWithoutRepeatingRequestOrShiftingShownTime() {
        markInstalledFromPlay()
        val clock = installTestClock()
        val pending = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                pending.task
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            viewModel.checkForUpdates()
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
            assertEquals(1, requests)

            // Recreating while in flight must deliver the single response to the recreated Activity.
            controller.recreate()
            val afterFirstRecreate = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            assertEquals(UpdateStatus.CHECKING, afterFirstRecreate.updateStatus.value)
            assertEquals(1, requests)

            val firstShownWall = clock.wallMs
            pending.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, afterFirstRecreate.updateStatus.value)
            assertEquals(firstShownWall, UpdateNoticeLimiter(app).lastShownAtMs())
            assertEquals(1, requests)

            // Recreating and repeated UI callbacks after showing must keep the result and original timestamp.
            clock.advance(10L * 60L * 1000L)
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            val recreatedVm = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            assertEquals(UpdateStatus.AVAILABLE, recreatedVm.updateStatus.value)
            recreatedVm.setUpdateScreenActive(true)
            recreatedVm.onAvailableUpdateShown()
            assertEquals(firstShownWall, UpdateNoticeLimiter(app).lastShownAtMs())
            assertEquals(1, requests)

            recreatedVm.markStoreUnavailable()
            assertEquals(UpdateStatus.CANNOT_OPEN, recreatedVm.updateStatus.value)
            controller.recreate()
            assertEquals(UpdateStatus.CANNOT_OPEN, ViewModelProvider(controller.get())[PlaybackViewModel::class.java].updateStatus.value)
            assertEquals(1, requests)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun stoppedActivityCompletionRecordsLimitOnlyWhenReturnedToActiveScreen() {
        markInstalledFromPlay()
        val clock = installTestClock()
        val pending = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                pending.task
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            viewModel.checkForUpdates()
            assertEquals(1, requests)

            // Move Activity to STOPPED before Google Play responds.
            controller.pause().stop()
            shadowOf(Looper.getMainLooper()).idle()

            pending.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
            assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

            // Returning to the active screen displays the saved result and starts the 24-hour window once.
            clock.advance(5L * 60L * 1000L)
            val displayedAt = clock.wallMs
            controller.start().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
            assertEquals(displayedAt, UpdateNoticeLimiter(app).lastShownAtMs())
            assertEquals(1, requests)

            // Repeated resume, recreation, or UI notification for the same result must not move the timestamp.
            clock.advance(60L * 1000L)
            controller.pause().stop()
            controller.start().resume()
            shadowOf(Looper.getMainLooper()).idle()
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            val recreatedVm = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            recreatedVm.setUpdateScreenActive(true)
            recreatedVm.onAvailableUpdateShown()
            assertEquals(displayedAt, UpdateNoticeLimiter(app).lastShownAtMs())
            assertEquals(1, requests)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun backgroundAvailableBefore24HourBoundaryResolvesAgainstCurrentTimeOnReturn() {
        markInstalledFromPlay()
        val startWall = 1_700_000_000_000L
        val clock = installTestClock(wallMs = startWall, elapsedMs = 10_000L, boot = 7)
        val pendingBeforeBoundary = TaskCompletionSource<AppUpdateInfo>()
        val pendingAcrossBoundary = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                when (requests) {
                    1 -> FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }.appUpdateInfo
                    2 -> pendingBeforeBoundary.task
                    else -> pendingAcrossBoundary.task
                }
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(controller.get())[PlaybackViewModel::class.java]
            viewModel.checkForUpdates()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
            assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())
            viewModel.dismissUpdates()

            // Response arrives in background 5s before limit ends; returning 1s before boundary shows COOLDOWN.
            clock.advance(UPDATE_NOTICE_COOLDOWN_MS - 5_000L)
            viewModel.checkForUpdates()
            controller.pause().stop()
            shadowOf(Looper.getMainLooper()).idle()
            pendingBeforeBoundary.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())

            clock.advance(4_000L) // 1s before 24h boundary
            controller.start().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.COOLDOWN, viewModel.updateStatus.value)
            assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())
            viewModel.dismissUpdates()

            // Response arrives in background 1s before limit ends; returning AFTER the 24h boundary shows AVAILABLE.
            viewModel.checkForUpdates()
            controller.pause().stop()
            shadowOf(Looper.getMainLooper()).idle()
            pendingAcrossBoundary.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())

            clock.advance(2_000L) // 1s past 24h boundary
            val secondDisplayedAt = clock.wallMs
            controller.start().resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
            assertEquals(secondDisplayedAt, UpdateNoticeLimiter(app).lastShownAtMs())
            assertEquals(3, requests)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun processDeathOrDismissWhileStoppedDoesNotConsumeCooldown() {
        markInstalledFromPlay()
        installTestClock()
        val firstPending = TaskCompletionSource<AppUpdateInfo>()
        val secondPending = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                when (requests) {
                    1 -> firstPending.task
                    2 -> secondPending.task
                    else -> FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }.appUpdateInfo
                }
            }
        }

        val savedState = Bundle()
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(first.get())[PlaybackViewModel::class.java]
            viewModel.checkForUpdates()
            first.pause().stop()
            shadowOf(Looper.getMainLooper()).idle()

            // Completed while stopped, then discarded before display -> does not consume limit.
            firstPending.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
            assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
            viewModel.dismissUpdates()
            assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

            // Completed while stopped, then process dies before Activity ever resumes -> does not consume limit.
            viewModel.checkForUpdates()
            secondPending.setResult(availableUpdateInfo())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
            assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
            first.saveInstanceState(savedState)
        } finally {
            first.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }

        val restored = Robolectric.buildActivity(MainActivity::class.java).create(savedState).start().resume().visible()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val restoredVm = ViewModelProvider(restored.get())[PlaybackViewModel::class.java]
            assertNull(restoredVm.updateStatus.value)
            assertEquals(2, requests)
            assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

            // A subsequent explicit check on the active screen can still show AVAILABLE.
            restoredVm.checkForUpdates()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, restoredVm.updateStatus.value)
            assertEquals(3, requests)
            assertTrue(UpdateNoticeLimiter(app).lastShownAtMs() != null)
        } finally {
            restored.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun processDeathRestorationDoesNotTriggerAutomaticPlayRequest() {
        markInstalledFromPlay()
        installTestClock()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }.appUpdateInfo
            }
        }

        val savedState = Bundle()
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val viewModel = ViewModelProvider(first.get())[PlaybackViewModel::class.java]
            viewModel.checkForUpdates()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
            assertEquals(1, requests)
            first.saveInstanceState(savedState)
        } finally {
            first.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }

        // Fresh Activity + ViewModelStore with savedInstanceState models task restoration after process death.
        val restored = Robolectric.buildActivity(MainActivity::class.java).create(savedState).start().resume().visible()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val restoredVm = ViewModelProvider(restored.get())[PlaybackViewModel::class.java]
            assertNull(restoredVm.updateStatus.value)
            assertEquals(1, requests)

            // Explicit user action after process death works and still enforces the persisted 24-hour cooldown.
            restoredVm.checkForUpdates()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(UpdateStatus.COOLDOWN, restoredVm.updateStatus.value)
            assertEquals(2, requests)
        } finally {
            restored.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun dismissingInFlightCheckCancelsAndDoesNotConsumeCooldown() {
        markInstalledFromPlay()
        installTestClock()
        val firstPending = TaskCompletionSource<AppUpdateInfo>()
        val secondPending = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                if (requests == 1) firstPending.task else secondPending.task
            }
        }

        val viewModel = PlaybackViewModel(app)
        viewModel.setUpdateScreenActive(true)
        viewModel.checkForUpdates()
        assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
        viewModel.dismissUpdates()
        assertNull(viewModel.updateStatus.value)

        firstPending.setResult(availableUpdateInfo())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

        viewModel.checkForUpdates()
        secondPending.setResult(availableUpdateInfo())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
        viewModel.onAvailableUpdateShown()
        assertTrue(UpdateNoticeLimiter(app).lastShownAtMs() != null)
    }

    @Test
    fun activeScreenAvailableWithoutUiConfirmationDoesNotConsumeLimit() {
        markInstalledFromPlay()
        val startWall = 1_700_000_000_000L
        val clock = installTestClock(wallMs = startWall, elapsedMs = 10_000L, boot = 4)
        val pendingSecond = TaskCompletionSource<AppUpdateInfo>()
        var requests = 0
        PlayUpdateRuntime.createManager = {
            CountingAppUpdateManager(FakeAppUpdateManager(app)) {
                requests++
                if (requests == 1) {
                    FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }.appUpdateInfo
                } else {
                    pendingSecond.task
                }
            }
        }

        val viewModel = PlaybackViewModel(app)
        viewModel.setUpdateScreenActive(true)
        viewModel.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()

        // Ready AVAILABLE on an active screen without UI confirmation must NOT record the limit yet.
        assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

        // Leaving the active screen before Compose places the dialog keeps the result pending and limit empty.
        viewModel.setUpdateScreenActive(false)
        assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
        viewModel.onAvailableUpdateShown() // Stale/inactive UI call is ignored.
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

        // Returning re-evaluates against the current clock and still waits for UI confirmation.
        clock.advance(30_000L)
        viewModel.setUpdateScreenActive(true)
        assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())

        // Confirming display records the timestamp exactly once; repeated confirmations are idempotent.
        val confirmedAt = clock.wallMs
        viewModel.onAvailableUpdateShown()
        assertEquals(confirmedAt, UpdateNoticeLimiter(app).lastShownAtMs())

        clock.advance(60_000L)
        viewModel.onAvailableUpdateShown()
        assertEquals(confirmedAt, UpdateNoticeLimiter(app).lastShownAtMs())

        // Stale calls after dismiss or during a new check must not modify the saved timestamp.
        viewModel.dismissUpdates()
        clock.advance(60_000L)
        viewModel.onAvailableUpdateShown()
        assertEquals(confirmedAt, UpdateNoticeLimiter(app).lastShownAtMs())

        viewModel.checkForUpdates()
        assertEquals(UpdateStatus.CHECKING, viewModel.updateStatus.value)
        viewModel.onAvailableUpdateShown()
        assertEquals(confirmedAt, UpdateNoticeLimiter(app).lastShownAtMs())
    }

    @Test
    fun availableNoticeLimitedToRolling24HoursAcrossRestartAndBoundary() {
        markInstalledFromPlay()
        val startWall = 1_700_000_000_000L
        val clock = installTestClock(wallMs = startWall, elapsedMs = 10_000L, boot = 5)
        var configureNext: FakeAppUpdateManager.() -> Unit = { setUpdateAvailable(5) }
        PlayUpdateRuntime.createManager = { FakeAppUpdateManager(app).apply(configureNext) }

        val firstVm = PlaybackViewModel(app)
        firstVm.setUpdateScreenActive(true)
        firstVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, firstVm.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
        firstVm.onAvailableUpdateShown()
        assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())
        firstVm.dismissUpdates()

        // Simulate app restart with a fresh ViewModel reading persisted SharedPreferences.
        val afterRestartVm = PlaybackViewModel(app)
        afterRestartVm.setUpdateScreenActive(true)
        clock.advance(60L * 60L * 1000L)
        afterRestartVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRestartVm.updateStatus.value)
        assertNotEquals(UpdateStatus.AVAILABLE, afterRestartVm.updateStatus.value)
        assertNotEquals(UpdateStatus.CURRENT, afterRestartVm.updateStatus.value)
        assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())
        afterRestartVm.dismissUpdates()

        // Other outcomes keep their semantics during the 24-hour window.
        configureNext = { setUpdateNotAvailable() }
        afterRestartVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.CURRENT, afterRestartVm.updateStatus.value)
        afterRestartVm.dismissUpdates()

        configureNext = { setInstallErrorCode(InstallErrorCode.ERROR_API_NOT_AVAILABLE) }
        afterRestartVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.FAILED, afterRestartVm.updateStatus.value)
        afterRestartVm.dismissUpdates()

        // Just before the 24-hour boundary: still suppressed, timestamp still anchored to first actual showing.
        configureNext = { setUpdateAvailable(5) }
        clock.advance(UPDATE_NOTICE_COOLDOWN_MS - 60L * 60L * 1000L - 1L)
        afterRestartVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRestartVm.updateStatus.value)
        assertEquals(startWall, UpdateNoticeLimiter(app).lastShownAtMs())
        afterRestartVm.dismissUpdates()

        // Exactly 24 hours after the last actual showing: allowed again and slides the rolling window on display.
        clock.advance(1L)
        val secondShownWall = clock.wallMs
        afterRestartVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, afterRestartVm.updateStatus.value)
        afterRestartVm.onAvailableUpdateShown()
        assertEquals(secondShownWall, UpdateNoticeLimiter(app).lastShownAtMs())
        afterRestartVm.dismissUpdates()

        // A reboot still respects the new 24-hour window anchored to the second actual showing.
        val afterRebootVm = PlaybackViewModel(app)
        afterRebootVm.setUpdateScreenActive(true)
        clock.reboot(advanceWallMs = UPDATE_NOTICE_COOLDOWN_MS - 1L)
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRebootVm.updateStatus.value)
        afterRebootVm.dismissUpdates()

        clock.advance(1L)
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, afterRebootVm.updateStatus.value)
    }

    @Test
    fun movingSystemClockBackwardsDoesNotReopenCooldownWindow() {
        markInstalledFromPlay()
        val startWall = 1_700_000_000_000L
        val clock = installTestClock(wallMs = startWall, elapsedMs = 50_000L, boot = 3)
        PlayUpdateRuntime.createManager = { FakeAppUpdateManager(app).apply { setUpdateAvailable(5) } }

        val firstVm = PlaybackViewModel(app)
        firstVm.setUpdateScreenActive(true)
        firstVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, firstVm.updateStatus.value)
        firstVm.onAvailableUpdateShown()
        firstVm.dismissUpdates()

        // Moving the system clock backwards within the same boot must not reopen the window.
        clock.wallMs -= 2L * 60L * 60L * 1000L
        clock.elapsedMs += 60_000L
        val restartedSameBoot = PlaybackViewModel(app)
        restartedSameBoot.setUpdateScreenActive(true)
        restartedSameBoot.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, restartedSameBoot.updateStatus.value)
        restartedSameBoot.dismissUpdates()

        // Still blocked 1 ms before 24 real monotonic hours elapse, even with wall clock moved far back.
        clock.wallMs -= 48L * 60L * 60L * 1000L
        clock.elapsedMs = 50_000L + UPDATE_NOTICE_COOLDOWN_MS - 1L
        restartedSameBoot.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, restartedSameBoot.updateStatus.value)
        restartedSameBoot.dismissUpdates()

        // Once 24 real monotonic hours elapse, showing is allowed again.
        clock.elapsedMs = 50_000L + UPDATE_NOTICE_COOLDOWN_MS
        restartedSameBoot.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, restartedSameBoot.updateStatus.value)
        restartedSameBoot.onAvailableUpdateShown()
        restartedSameBoot.dismissUpdates()

        // Even after a reboot (wall-clock fallback), negative elapsed time must not reopen the window.
        val shownBeforeRebootWall = clock.wallMs
        clock.reboot(advanceWallMs = -3L * 60L * 60L * 1000L)
        val afterRebootVm = PlaybackViewModel(app)
        afterRebootVm.setUpdateScreenActive(true)
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRebootVm.updateStatus.value)
        afterRebootVm.dismissUpdates()

        // Wall-clock fallback without BOOT_COUNT also stays closed when clock moves backwards and opens at 24h.
        clock.boot = -1
        clock.wallMs = shownBeforeRebootWall - 1L
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRebootVm.updateStatus.value)
        afterRebootVm.dismissUpdates()

        clock.wallMs = shownBeforeRebootWall + UPDATE_NOTICE_COOLDOWN_MS - 1L
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.COOLDOWN, afterRebootVm.updateStatus.value)
        afterRebootVm.dismissUpdates()

        clock.wallMs = shownBeforeRebootWall + UPDATE_NOTICE_COOLDOWN_MS
        afterRebootVm.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, afterRebootVm.updateStatus.value)
    }

    @Test
    fun currentAndFailedOutcomesDoNotTriggerCooldown() {
        markInstalledFromPlay()
        val clock = installTestClock()
        var configureNext: FakeAppUpdateManager.() -> Unit = { setUpdateNotAvailable() }
        PlayUpdateRuntime.createManager = { FakeAppUpdateManager(app).apply(configureNext) }

        val viewModel = PlaybackViewModel(app)
        viewModel.setUpdateScreenActive(true)
        viewModel.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.CURRENT, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
        viewModel.dismissUpdates()

        configureNext = { setInstallErrorCode(InstallErrorCode.ERROR_API_NOT_AVAILABLE) }
        clock.advance(1_000L)
        viewModel.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.FAILED, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
        viewModel.dismissUpdates()

        configureNext = { setUpdateAvailable(5) }
        clock.advance(1_000L)
        viewModel.checkForUpdates()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UpdateStatus.AVAILABLE, viewModel.updateStatus.value)
        assertNull(UpdateNoticeLimiter(app).lastShownAtMs())
        viewModel.onAvailableUpdateShown()
        assertEquals(clock.wallMs, UpdateNoticeLimiter(app).lastShownAtMs())
    }

    @Test
    fun updateCooldownStringExistsInAllSupportedLocales() {
        AppLanguage.entries.forEach { language ->
            val localized = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag(language.tag)))
            })
            assertTrue(localized.getString(R.string.update_cooldown).isNotBlank())
        }
    }

    private fun installTestClock(
        wallMs: Long = 1_700_000_000_000L,
        elapsedMs: Long = 10_000L,
        boot: Int = 1,
    ): TestClock {
        val clock = TestClock(wallMs, elapsedMs, boot)
        PlayUpdateRuntime.nowMs = { clock.wallMs }
        PlayUpdateRuntime.elapsedNowMs = { clock.elapsedMs }
        PlayUpdateRuntime.bootCount = { clock.boot }
        return clock
    }

    private fun resetAndroidViewModelFactory() {
        // AndroidViewModelFactory caches a process-wide Application; clear it between Robolectric tests.
        ViewModelProvider.AndroidViewModelFactory::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == ViewModelProvider.AndroidViewModelFactory::class.java }
            .forEach { field ->
                field.isAccessible = true
                field.set(null, null)
            }
    }

    private fun markInstalledFromPlay() {
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, "com.android.vending", "com.android.vending")
    }

    private fun availableUpdateInfo(): AppUpdateInfo {
        val fake = FakeAppUpdateManager(app).apply { setUpdateAvailable(5) }
        val task = fake.appUpdateInfo
        shadowOf(Looper.getMainLooper()).idle()
        return task.result
    }

    private fun check(configure: FakeAppUpdateManager.() -> Unit) = runBlocking {
        val fake = FakeAppUpdateManager(app).apply(configure)
        val result = async(start = CoroutineStart.UNDISPATCHED) { checkPlayUpdate(app) { fake } }
        shadowOf(Looper.getMainLooper()).idle()
        result.await()
    }

    private class TestClock(
        var wallMs: Long,
        var elapsedMs: Long,
        var boot: Int,
    ) {
        fun advance(deltaMs: Long) {
            wallMs += deltaMs
            elapsedMs += deltaMs
        }

        fun reboot(advanceWallMs: Long) {
            boot++
            wallMs += advanceWallMs
            elapsedMs = 1_000L
        }
    }

    private class CountingAppUpdateManager(
        private val delegate: FakeAppUpdateManager,
        private val onRequest: () -> Task<AppUpdateInfo>,
    ) : AppUpdateManager by delegate {
        override fun getAppUpdateInfo(): Task<AppUpdateInfo> = onRequest()
    }
}