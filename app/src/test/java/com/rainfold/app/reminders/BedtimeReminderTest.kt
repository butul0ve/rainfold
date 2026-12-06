package com.rainfold.app.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.core.content.edit
import com.rainfold.app.player.PlaybackService
import com.rainfold.app.ui.PlaybackViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class BedtimeReminderTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun leavePlaybackServiceDisconnected() {
        shadowOf(context).declareComponentUnbindable(ComponentName(context, PlaybackService::class.java))
    }

    @Test
    fun `reminders start disabled and enabling schedules one local alarm which disabling cancels`() {
        val reminder = BedtimeReminder(context)
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        assertFalse(reminder.settings.enabled)
        reminder.schedule()
        assertTrue(alarms.scheduledAlarms.isEmpty())
        reminder.configure(ReminderSettings(true, 23 * 60 + 15))
        assertEquals(ReminderSettings(true, 23 * 60 + 15), BedtimeReminder(context).settings)
        assertEquals(1, alarms.scheduledAlarms.size)
        assertEquals(AlarmManager.RTC_WAKEUP, alarms.scheduledAlarms.single().type)
        reminder.schedule()
        assertEquals(1, alarms.scheduledAlarms.size)
        reminder.ensureScheduled()
        assertEquals(2, alarms.scheduledAlarms.size)
        reminder.configure(reminder.settings.copy(enabled = false))
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `opening app with unchanged settings preserves overdue alarm awaiting delivery`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val settings = ReminderSettings(true)
        BedtimeReminder(context).configure(settings)
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val pending = requireNotNull(alarms.scheduledAlarms.single().operation)
        val overdue = System.currentTimeMillis() - 5 * 60_000L
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, overdue, pending)

        val viewModel = PlaybackViewModel(context)
        assertEquals(settings, viewModel.state.value.reminder)
        val primary = alarms.scheduledAlarms.single { it.operation == pending }
        assertEquals(overdue, primary.triggerAtMs)
        viewModel.configureReminder(settings)
        PlaybackViewModel(context)
        assertEquals(2, alarms.scheduledAlarms.size)
        assertEquals(primary, alarms.scheduledAlarms.single { it.operation == pending })

        val recovery = requireNotNull(alarms.scheduledAlarms.single { it.operation != pending }.operation)
        val queuedRecovery = Intent(shadowOf(recovery).savedIntent)
        alarms.fireAlarm(primary)
        shadowOf(Looper.getMainLooper()).idle()
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifications = shadowOf(notificationManager)
        assertEquals(1, notifications.allNotifications.size)
        val next = alarms.scheduledAlarms.single()

        notificationManager.cancel(BedtimeReminder.NOTIFICATION_ID)
        BedtimeReminderReceiver().onReceive(context, queuedRecovery)
        assertTrue(notifications.allNotifications.isEmpty())
        assertEquals(next, alarms.scheduledAlarms.single())
    }

    @Test
    fun `opening app schedules the next reminder when only stale schedule metadata remains`() {
        val settings = ReminderSettings(true)
        BedtimeReminder(context).configure(settings)
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val pending = requireNotNull(alarms.scheduledAlarms.single().operation)
        manager.cancel(pending)
        pending.cancel()
        val now = ZonedDateTime.now()
        context.getSharedPreferences("bedtime", Context.MODE_PRIVATE).edit {
            putLong("scheduled_at", now.minusDays(3).toInstant().toEpochMilli())
        }

        val viewModel = PlaybackViewModel(context)
        assertEquals(settings, viewModel.state.value.reminder)
        assertTrue(alarms.scheduledAlarms.single().triggerAtMs > now.toInstant().toEpochMilli())
    }

    @Test
    fun `opening app restores delivery when only the alarm was canceled`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val settings = ReminderSettings(true)
        BedtimeReminder(context).configure(settings)
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val original = alarms.scheduledAlarms.single()
        val pending = requireNotNull(original.operation)
        manager.cancel(pending)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertEquals(pending, PendingIntent.getBroadcast(
            context, 0, Intent(context, BedtimeReminderReceiver::class.java).setAction(BedtimeReminder.ACTION),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ))

        val viewModel = PlaybackViewModel(context)
        assertEquals(settings, viewModel.state.value.reminder)
        val restored = alarms.scheduledAlarms.single()
        assertEquals(original.triggerAtMs, restored.triggerAtMs)
        alarms.fireAlarm(restored)
        shadowOf(Looper.getMainLooper()).idle()

        val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))
        assertEquals(1, notifications.allNotifications.size)
        assertEquals(1, alarms.scheduledAlarms.size)
    }

    @Test
    fun `opening app preserves a queued alarm created before schedule metadata was stored`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSharedPreferences("bedtime", Context.MODE_PRIVATE).edit { putBoolean("enabled", true) }
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(manager)
        val pending = PendingIntent.getBroadcast(
            context, 0, Intent(context, BedtimeReminderReceiver::class.java).setAction(BedtimeReminder.ACTION),
            PendingIntent.FLAG_IMMUTABLE,
        )
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() - 60_000L, pending)
        val original = alarms.scheduledAlarms.single()

        PlaybackViewModel(context)
        assertEquals(original, alarms.scheduledAlarms.single { it.operation == pending })
        alarms.fireAlarm(original)
        shadowOf(Looper.getMainLooper()).idle()

        val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))
        assertEquals(1, notifications.allNotifications.size)
        assertEquals(1, alarms.scheduledAlarms.size)
    }

    @Test
    fun `delivery is silent and optional and reschedules without launching playback`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val reminder = BedtimeReminder(context)
        val notifications = context.getSystemService(NotificationManager::class.java)
        val receiver = BedtimeReminderReceiver()
        receiver.onReceive(context, Intent(BedtimeReminder.ACTION))
        assertEquals(0, shadowOf(notifications).allNotifications.size)
        reminder.configure(ReminderSettings(true))
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        alarms.fireAlarm(alarms.scheduledAlarms.single())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, shadowOf(notifications).allNotifications.size)
        val channel = notifications.getNotificationChannel(BedtimeReminder.CHANNEL)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertNull(shadowOf(context).nextStartedActivity)
        assertNull(shadowOf(context).nextStartedService)
        assertEquals(1, alarms.scheduledAlarms.size)
        reminder.configure(ReminderSettings(false))
        assertEquals(0, shadowOf(notifications).allNotifications.size)
    }

    @Test
    fun `reboot and clock changes only reschedule an opted in reminder`() {
        BedtimeReminder(context).configure(ReminderSettings(true, 420))
        listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED).forEach { action ->
            BedtimeReminderReceiver().onReceive(context, Intent(action))
            assertEquals(1, shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.size)
            assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.size)
        }
    }

    @Test
    @Config(sdk = [35])
    fun `denied notification permission never posts or starts playback`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        BedtimeReminder(context).configure(ReminderSettings(true))
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        alarms.fireAlarm(alarms.scheduledAlarms.single())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.size)
        assertNull(shadowOf(context).nextStartedService)
    }
}