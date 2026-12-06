package com.rainfold.app.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import com.rainfold.app.MainActivity
import com.rainfold.app.R
import com.rainfold.app.domain.LocalSessionTime
import com.rainfold.app.localization.LanguageSettings
import java.time.ZonedDateTime

data class ReminderSettings(val enabled: Boolean = false, val minuteOfDay: Int = 22 * 60 + 30)

/** Inexact, local and silent. No exact-alarm access or network is needed. */
class BedtimeReminder(private val context: Context) {
    private val preferences = context.getSharedPreferences("bedtime", Context.MODE_PRIVATE)
    private val alarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val scheduleVersion get() = preferences.getLong(SCHEDULE_VERSION, 0L)

    val settings: ReminderSettings get() = ReminderSettings(preferences.getBoolean("enabled", false),
        preferences.getInt("minute", 22 * 60 + 30).coerceIn(0, 1439))

    fun configure(settings: ReminderSettings) {
        require(settings.minuteOfDay in 0..1439)
        if (settings == this.settings) return
        preferences.edit {
            putBoolean("enabled", settings.enabled)
            putInt("minute", settings.minuteOfDay)
        }
        schedule()
        if (!settings.enabled) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun ensureScheduled() {
        val settings = settings
        if (!settings.enabled) return

        // A live token can outlast its alarm. Use the other request to leave a queued alarm intact.
        val requestCode = when {
            pendingIntent(PRIMARY_ALARM, PendingIntent.FLAG_NO_CREATE) != null -> RECOVERY_ALARM
            pendingIntent(RECOVERY_ALARM, PendingIntent.FLAG_NO_CREATE) != null -> PRIMARY_ALARM
            else -> {
                // Schedule metadata can survive a backup restore without any alarm tokens.
                schedule()
                return
            }
        }
        val scheduledAt = preferences.getLong(SCHEDULED_AT, 0L)
        val at = scheduledAt.takeIf { it != 0L } ?: nextTriggerAt(settings.minuteOfDay)
        setAlarm(requestCode, at)
    }

    private fun pendingIntent(requestCode: Int, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context, requestCode, Intent(context, BedtimeReminderReceiver::class.java)
            .setAction(ACTION)
            .putExtra(SCHEDULE_VERSION, scheduleVersion),
        flags or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun setAlarm(requestCode: Int, at: Long) {
        val pending = requireNotNull(pendingIntent(requestCode, PendingIntent.FLAG_UPDATE_CURRENT))
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
    }

    private fun cancelAlarm(requestCode: Int) {
        val pending = pendingIntent(requestCode, PendingIntent.FLAG_NO_CREATE) ?: return
        alarmManager.cancel(pending)
        pending.cancel()
    }

    private fun nextTriggerAt(minuteOfDay: Int): Long =
        LocalSessionTime.next(minuteOfDay, ZonedDateTime.now()).toInstant().toEpochMilli()

    fun schedule() {
        cancelAlarm(PRIMARY_ALARM)
        cancelAlarm(RECOVERY_ALARM)
        val settings = settings
        val version = scheduleVersion + 1
        if (!settings.enabled) {
            preferences.edit {
                remove(SCHEDULED_AT)
                putLong(SCHEDULE_VERSION, version)
            }
            return
        }
        val at = nextTriggerAt(settings.minuteOfDay)
        preferences.edit {
            putLong(SCHEDULED_AT, at)
            putLong(SCHEDULE_VERSION, version)
        }
        setAlarm(PRIMARY_ALARM, at)
    }

    fun onAlarm(intent: Intent) {
        // Both alarms can be dispatched before either broadcast is handled. Version 0 also accepts a legacy alarm.
        if (!settings.enabled || intent.getLongExtra(SCHEDULE_VERSION, 0L) != scheduleVersion) return
        schedule()
        showNotification()
    }

    private fun showNotification() {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (!manager.areNotificationsEnabled()) return
        val localized = LanguageSettings(context).localizedContext()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, localized.getString(R.string.bedtime_reminder),
            NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null); enableVibration(false) })
        val launch = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(NOTIFICATION_ID, Notification.Builder(localized, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(localized.getString(R.string.bedtime_reminder))
            .setContentText(localized.getString(R.string.bedtime_message)).setContentIntent(launch)
            .setAutoCancel(true).build())
    }

    companion object {
        private const val PRIMARY_ALARM = 0
        private const val RECOVERY_ALARM = 1
        private const val SCHEDULED_AT = "scheduled_at"
        private const val SCHEDULE_VERSION = "schedule_version"
        const val ACTION = "com.rainfold.app.BEDTIME"
        const val CHANNEL = "bedtime"
        const val NOTIFICATION_ID = 2001
    }
}

class BedtimeReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminder = BedtimeReminder(context)
        if (intent.action == BedtimeReminder.ACTION) reminder.onAlarm(intent) else reminder.schedule()
    }
}