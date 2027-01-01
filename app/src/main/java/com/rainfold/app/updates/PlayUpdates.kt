package com.rainfold.app.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val PLAY_PACKAGE = "com.android.vending"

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

internal enum class UpdateStatus { CHECKING, AVAILABLE, CURRENT, FAILED, CANNOT_OPEN }

internal suspend fun checkPlayUpdate(
    context: Context,
    manager: () -> AppUpdateManager = { AppUpdateManagerFactory.create(context.applicationContext) },
): UpdateStatus = withTimeoutOrNull(10_000) {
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
                continuation.resume(result)
            }
        } catch (_: RuntimeException) {
            continuation.resume(UpdateStatus.FAILED)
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