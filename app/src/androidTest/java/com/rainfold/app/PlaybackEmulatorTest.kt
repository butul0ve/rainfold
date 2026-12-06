package com.rainfold.app

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rainfold.app.player.PlaybackService
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import android.media.session.MediaController as SystemMediaController

@RunWith(AndroidJUnit4::class)
class PlaybackEmulatorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var controller: MediaController

    @Before fun connect() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        controller = MediaController.Builder(context, token).setApplicationLooper(Looper.getMainLooper())
            .buildAsync().get(30, TimeUnit.SECONDS)
    }

    @After fun disconnect() {
        if (::controller.isInitialized) main { controller.release() }
    }

    @Test fun backgroundControls() {
        startScene(0)
        background()
        // Use the same platform session token exposed to Android's media controls.
        val manager = context.getSystemService(NotificationManager::class.java)
        fun mediaToken(): MediaSession.Token? = manager.activeNotifications.firstNotNullOfOrNull {
            it.notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
        }
        await("system media notification") { mediaToken() != null }
        val controls = SystemMediaController(context, checkNotNull(mediaToken())).transportControls
        controls.pause()
        await("paused") { status() == "paused" && !holdsPlaybackLock() }
        val resumeTime = SystemClock.elapsedRealtime()
        controls.play()
        await("resumed") { status() == "playing" && holdsPlaybackLock() }
        await("audible frames after resume", 30_000) {
            assertEquals("Playback interrupted after resume", "playing", status())
            latestSample()?.let { it.time > resumeTime && it.frames > 0 && it.audible } == true
        }
        controls.stop()
        await("stopped") { status() == "idle" && !holdsPlaybackLock() }
    }

    // The host runs both phases with a process restart between invocations.
    @Test fun restoredScene() {
        val phase = InstrumentationRegistry.getArguments().getString("restorePhase")
        assumeTrue(phase == "prepare" || phase == "verify")
        if (phase == "prepare") {
            command(PlaybackService.SCENE, Bundle().apply {
                putString("operation", "select")
                putString("id", "builtin:quiet-focus")
            })
        }
        await("restored scene in idle") {
            main { controller.sessionExtras.getString("status") == "idle" &&
                controller.sessionExtras.getBoolean("rainEnabled") &&
                controller.sessionExtras.getString("sceneLibrary")?.let {
                    JSONObject(it).optString("selected") == "builtin:quiet-focus"
                } == true }
        }
        assertFalse(holdsPlaybackLock())
    }

    @Test fun twoHourPlayback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("suite") == "weekly")
        val duration = TimeUnit.HOURS.toMillis(2)
        val start = SystemClock.elapsedRealtime()
        startScene(duration)
        background()
        var previous: Sample? = null
        var intervalsWithUnderruns = 0
        // Leave the final seconds for the natural timer transition.
        while (SystemClock.elapsedRealtime() - start < duration - 60_000) {
            SystemClock.sleep(30_000)
            assertEquals("playing", status())
            assertTrue("playback wake lock released early", holdsPlaybackLock())
            assertFalse("screen woke up", context.getSystemService(PowerManager::class.java).isInteractive)
            val sample = checkNotNull(latestSample()) { "No AudioTrack diagnostic" }
            assertTrue("Silent render buffer", sample.audible)
            assertTrue("Stale AudioTrack diagnostic", SystemClock.elapsedRealtime() - sample.time in 0..20_000)
            previous?.let { before ->
                assertEquals("Renderer restarted", before.renderer, sample.renderer)
                val elapsed = sample.time - before.time
                // Allow scheduling jitter, but require at least 90% of the 48 kHz rate.
                assertTrue("AudioTrack too slow: $before -> $sample",
                    elapsed > 0 && sample.frames - before.frames >= elapsed * 48 * 0.9)
                intervalsWithUnderruns = if (sample.underruns > before.underruns) intervalsWithUnderruns + 1 else 0
                assertTrue("Underruns in three consecutive intervals: $sample", intervalsWithUnderruns < 3)
            }
            previous = sample
        }
        await("timer expiry and wake lock release", 150_000) { status() == "idle" && !holdsPlaybackLock() }
        assertTrue("AudioTrack was not released", "AudioTrack released" in audioLog())
        assertTrue("session ended early", SystemClock.elapsedRealtime() - start >= duration)
    }

    private fun startScene(duration: Long) {
        command(PlaybackService.UPDATE, Bundle().apply { putLong("duration", duration) })
        command(PlaybackService.SCENE, Bundle().apply {
            putString("operation", "play")
            putString("id", "builtin:quiet-focus")
        })
        await("playing rain mix") {
            status() == "playing" && main { controller.sessionExtras.getBoolean("rainEnabled") } && holdsPlaybackLock()
        }
    }

    private fun background() {
        shell("input keyevent KEYCODE_HOME")
        shell("input keyevent KEYCODE_SLEEP")
        await("screen off") { !context.getSystemService(PowerManager::class.java).isInteractive }
    }

    private fun status() = main {
        check(!controller.sessionExtras.getBoolean("failed")) { "PlaybackService reported audio failure" }
        controller.sessionExtras.getString("status")
    }

    private data class Sample(val time: Long, val audible: Boolean, val renderer: Long, val frames: Long, val underruns: Int)

    private val diagnostic = Regex("""time=(\d+) audible=(true|false) renderer=(\d+) head=(\d+) underruns=(\d+)""")

    private fun latestSample(): Sample? = diagnostic.findAll(audioLog()).lastOrNull()?.let {
        val (time, audible, renderer, frames, underruns) = it.destructured
        Sample(time.toLong(), audible.toBoolean(), renderer.toLong(), frames.toLong(), underruns.toInt())
    }

    private fun audioLog() = shell("logcat -d --pid=${Process.myPid()} -s RainfoldAudio:D")

    private fun holdsPlaybackLock() = shell("dumpsys power").lineSequence().any {
        "PARTIAL_WAKE_LOCK" in it && "Rainfold:Playback" in it
    }

    private fun command(action: String, args: Bundle) {
        val result = main { controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
        assertEquals(SessionResult.RESULT_SUCCESS, result.get(10, TimeUnit.SECONDS).resultCode)
    }

    private fun await(label: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeout
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < until) { "Timed out waiting for $label" }
            SystemClock.sleep(200)
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun <T> main(action: () -> T): T {
        val task = FutureTask(Callable { action() })
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}