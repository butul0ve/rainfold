package com.rainfold.app

import android.content.ComponentName
import android.content.Intent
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
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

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
        shell("input keyevent KEYCODE_MEDIA_PAUSE")
        await("paused") { status() == "paused" && !holdsPlaybackLock() }
        shell("input keyevent KEYCODE_MEDIA_PLAY")
        await("resumed") { status() == "playing" && holdsPlaybackLock() }
        shell("input keyevent KEYCODE_MEDIA_STOP")
        await("stopped") { status() == "idle" && !holdsPlaybackLock() }
    }

    // CI starts this method in a fresh process after backgroundControls.
    @Test fun restoredScene() {
        await("restored scene in idle") {
            main { controller.sessionExtras.getString("status") == "idle" &&
                controller.sessionExtras.getBoolean("rainEnabled") &&
                controller.mediaMetadata.title.toString() == "Quiet Focus" }
        }
        assertFalse(holdsPlaybackLock())
    }

    @Test fun twoHourPlayback() {
        val duration = TimeUnit.HOURS.toMillis(2)
        val start = SystemClock.elapsedRealtime()
        startScene(duration)
        background()
        val sample = Regex("""renderer=(\d+) head=(\d+) underruns=(\d+)""")
        var lastHead = 0
        var renderer: String? = null
        // Leave the final seconds for the natural timer transition.
        while (SystemClock.elapsedRealtime() - start < duration - 60_000) {
            SystemClock.sleep(30_000)
            assertEquals("playing", status())
            assertTrue("playback wake lock released early", holdsPlaybackLock())
            assertFalse("screen woke up", context.getSystemService(PowerManager::class.java).isInteractive)
            val log = audioLog()
            val latest = sample.findAll(log).lastOrNull() ?: error("No AudioTrack diagnostic")
            val (id, position, underruns) = latest.destructured
            if (renderer != null) assertEquals("renderer restarted", renderer, id)
            renderer = id
            assertTrue("AudioTrack stalled at $position frames (underruns=$underruns)", position.toInt() > lastHead)
            lastHead = position.toInt()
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