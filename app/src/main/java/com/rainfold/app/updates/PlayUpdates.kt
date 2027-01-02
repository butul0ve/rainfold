package com.rainfold.app.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import androidx.core.net.toUri
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val PLAY_PACKAGE = "com.android.vending"
internal const val UPDATE_CHECK_TIMEOUT_MS = 10_000L
internal const val UPDATE_NOTICE_COOLDOWN_MS = 24L * 60L * 60L * 1000L

@Suppress("DEPRECATION")
internal fun Context.installedFromPlay(): Boolean = try {
    val installer = if (Build.VERSION.SDK_INT >= 30) {
        packageManager.getInstallSourceInfo(packageName).installingPackageName
    } else {
        packageManager.getInstallerPackageName(packageName)
    }
    installer == PLAY_PACKAGE
} catch (_: PackageManager.NameNotFoundException) {
    false
}

enum class UpdateStatus { CHECKING, AVAILABLE, COOLDOWN, CURRENT, FAILED, CANNOT_OPEN }

internal object PlayUpdateRuntime {
    var createManager: (Context) -> AppUpdateManager = { AppUpdateManagerFactory.create(it.applicationContext) }
    var nowMs: () -> Long = System::currentTimeMillis
    var elapsedNowMs: () -> Long = SystemClock::elapsedRealtime
    var bootCount: (Context) -> Int = { context ->
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }
    var timeoutMs: Long = UPDATE_CHECK_TIMEOUT_MS

    fun reset() {
        createManager = { AppUpdateManagerFactory.create(it.applicationContext) }
        nowMs = System::currentTimeMillis
        elapsedNowMs = SystemClock::elapsedRealtime
        bootCount = { context ->
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }
        timeoutMs = UPDATE_CHECK_TIMEOUT_MS
    }
}

internal class UpdateNoticeLimiter(
    private val preferences: SharedPreferences,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val elapsedNowMs: () -> Long = SystemClock::elapsedRealtime,
    private val bootCount: () -> Int = { -1 },
    private val cooldownMs: Long = UPDATE_NOTICE_COOLDOWN_MS,
) {
    constructor(
        context: Context,
        nowMs: () -> Long = System::currentTimeMillis,
        elapsedNowMs: () -> Long = SystemClock::elapsedRealtime,
        bootCount: () -> Int = { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) },
    ) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        nowMs,
        elapsedNowMs,
        bootCount,
    )

    fun lastShownAtMs(): Long? =
        if (preferences.contains(KEY_LAST_SHOWN_AT)) preferences.getLong(KEY_LAST_SHOWN_AT, 0L) else null

    fun canShowAvailableNotice(
        now: Long = nowMs(),
        elapsed: Long = elapsedNowMs(),
        boot: Int = bootCount(),
    ): Boolean {
        val lastWall = lastShownAtMs() ?: return true
        val lastBoot = preferences.getInt(KEY_LAST_SHOWN_BOOT, -1)
        val lastElapsed = if (preferences.contains(KEY_LAST_SHOWN_ELAPSED)) {
            preferences.getLong(KEY_LAST_SHOWN_ELAPSED, -1L)
        } else {
            -1L
        }
        if (boot >= 0 && lastBoot == boot && lastElapsed >= 0L && elapsed >= lastElapsed) {
            return elapsed - lastElapsed >= cooldownMs
        }
        return now >= lastWall && now - lastWall >= cooldownMs
    }

    fun recordAvailableNoticeShown(
        now: Long = nowMs(),
        elapsed: Long = elapsedNowMs(),
        boot: Int = bootCount(),
    ) {
        preferences.edit {
            putLong(KEY_LAST_SHOWN_AT, now)
            if (boot >= 0 && elapsed >= 0L) {
                putLong(KEY_LAST_SHOWN_ELAPSED, elapsed)
                putInt(KEY_LAST_SHOWN_BOOT, boot)
            } else {
                remove(KEY_LAST_SHOWN_ELAPSED)
                remove(KEY_LAST_SHOWN_BOOT)
            }
        }
    }

    companion object {
        internal const val PREFS_NAME = "play_updates"
        internal const val KEY_LAST_SHOWN_AT = "last_available_shown_at"
        internal const val KEY_LAST_SHOWN_ELAPSED = "last_available_shown_elapsed"
        internal const val KEY_LAST_SHOWN_BOOT = "last_available_shown_boot"
    }
}

internal class PlayUpdateController(
    private val scope: CoroutineScope,
    private val isInstalledFromPlay: () -> Boolean,
    private val checkUpdate: suspend () -> UpdateStatus,
    private val limiter: UpdateNoticeLimiter,
) {
    private val mutableStatus = MutableStateFlow<UpdateStatus?>(null)
    val status: StateFlow<UpdateStatus?> = mutableStatus.asStateFlow()

    private var checkJob: Job? = null
    private var checkGeneration = 0L
    private var screenActive = false
    private var pendingAvailable = false
    private var availableShownForGeneration: Long? = null

    fun setScreenActive(active: Boolean) {
        screenActive = active
        if (active) {
            resolvePendingAvailable()
        } else if (mutableStatus.value == UpdateStatus.AVAILABLE && availableShownForGeneration != checkGeneration) {
            // Unconfirmed AVAILABLE lost the active screen before Compose placed the dialog.
            pendingAvailable = true
            mutableStatus.value = UpdateStatus.CHECKING
        }
    }

    fun startCheck() {
        if (!isInstalledFromPlay()) return
        if (checkJob?.isActive == true || pendingAvailable) return
        val generation = ++checkGeneration
        pendingAvailable = false
        availableShownForGeneration = null
        mutableStatus.value = UpdateStatus.CHECKING
        checkJob = scope.launch {
            val raw = checkUpdate()
            if (!isActive || checkGeneration != generation) return@launch
            if (raw == UpdateStatus.AVAILABLE) {
                pendingAvailable = true
                if (screenActive) resolvePendingAvailable()
            } else {
                mutableStatus.value = raw
            }
        }
    }

    fun onAvailableShown() {
        if (!screenActive || mutableStatus.value != UpdateStatus.AVAILABLE) return
        val generation = checkGeneration
        if (availableShownForGeneration == generation) return
        if (limiter.canShowAvailableNotice()) {
            limiter.recordAvailableNoticeShown()
            availableShownForGeneration = generation
        } else {
            mutableStatus.value = UpdateStatus.COOLDOWN
        }
    }

    fun onOpenStoreFailed() {
        if (mutableStatus.value != null) {
            mutableStatus.value = UpdateStatus.CANNOT_OPEN
        }
    }

    fun dismiss() {
        checkGeneration++
        pendingAvailable = false
        availableShownForGeneration = null
        checkJob?.cancel()
        checkJob = null
        mutableStatus.value = null
    }

    private fun resolvePendingAvailable() {
        if (!screenActive || !pendingAvailable) return
        pendingAvailable = false
        mutableStatus.value = if (limiter.canShowAvailableNotice()) {
            UpdateStatus.AVAILABLE
        } else {
            UpdateStatus.COOLDOWN
        }
    }
}

internal suspend fun checkPlayUpdate(
    context: Context,
    timeoutMs: Long = UPDATE_CHECK_TIMEOUT_MS,
    manager: () -> AppUpdateManager = { AppUpdateManagerFactory.create(context.applicationContext) },
): UpdateStatus = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
        try {
            manager().appUpdateInfo.addOnCompleteListener { task ->
                val availability = if (task.isSuccessful) task.result.updateAvailability() else null
                val result = when (availability) {
                    UpdateAvailability.UPDATE_AVAILABLE,
                    UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> UpdateStatus.AVAILABLE
                    UpdateAvailability.UPDATE_NOT_AVAILABLE -> UpdateStatus.CURRENT
                    else -> UpdateStatus.FAILED
                }
                if (continuation.isActive) continuation.resume(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            if (continuation.isActive) continuation.resume(UpdateStatus.FAILED)
        }
    }
} ?: UpdateStatus.FAILED

internal fun Context.openPlayListing(): Boolean {
    val native = Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri()).setPackage(PLAY_PACKAGE)
    val web = Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$packageName".toUri())
    for (intent in listOf(native, web)) {
        try {
            startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // The store or browser may be missing.
        } catch (_: SecurityException) {
            // The handler may be blocked by policy.
        }
    }
    return false
}