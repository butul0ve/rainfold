package com.rainfold.app.player

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.rainfold.app.domain.NoiseMix
import com.rainfold.app.domain.NoiseType
import com.rainfold.app.domain.PlaybackCommand
import com.rainfold.app.domain.PlaybackSession
import com.rainfold.app.domain.PlaybackState
import com.rainfold.app.domain.SceneLibrary
import com.rainfold.app.domain.ScenePurpose
import com.rainfold.app.domain.SessionSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackServiceTest {
    @Test
    fun `empty sticky restart stops the matching start and cancels updates`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val handler = ReflectionHelpers.getField<Handler>(service, "handler")
        val tick = ReflectionHelpers.getField<Runnable>(service, "tick")
        try {
            assertTrue(handler.hasCallbacks(tick))
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 7))
            assertEquals(7, shadowOf(service).stopSelfId)
            assertFalse(handler.hasCallbacks(tick))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `explicit idle start keeps the service running`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val service = controller.get()
            assertEquals(Service.START_STICKY, service.onStartCommand(Intent(), 0, 1))
            assertFalse(shadowOf(service).isStoppedBySelf)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `sticky restart keeps an idle session with a connected controller`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val session = service.onGetSessionForTest()
        val connection = MediaController.Builder(service, session.token).buildAsync()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            connection.get(5, TimeUnit.SECONDS)
            assertTrue(session.connectedControllers.isNotEmpty())
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
            assertFalse(shadowOf(service).isStoppedBySelf)
        } finally {
            MediaController.releaseFuture(connection)
            controller.destroy()
        }
    }

    @Test
    fun `restored focus break expiry does not stop a connected controller`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 3)
        context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
            .putLong("breakDeadline", SystemClock.elapsedRealtime() + 1_000)
            .putInt("breakBoot", 3)
            .apply()
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val session = service.onGetSessionForTest()
        val connection = MediaController.Builder(service, session.token).buildAsync()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            connection.get(5, TimeUnit.SECONDS)
            assertTrue(session.connectedControllers.isNotEmpty())
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            assertFalse(shadowOf(service).isStoppedBySelf)
            assertTrue(session.connectedControllers.isNotEmpty())
        } finally {
            MediaController.releaseFuture(connection)
            controller.destroy()
        }
    }

    @Test
    fun `empty sticky restart stops after the restored focus break expires`() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 3)
        context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
            .putLong("breakDeadline", SystemClock.elapsedRealtime() + 60_000)
            .putInt("breakBoot", 3)
            .apply()
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 2))
            val handler = ReflectionHelpers.getField<Handler>(service, "handler")
            val tick = ReflectionHelpers.getField<Runnable>(service, "tick")
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofSeconds(59))
            assertFalse(shadowOf(service).isStoppedBySelf)
            looper.idleFor(Duration.ofSeconds(2))
            assertEquals(2, shadowOf(service).stopSelfId)
            assertFalse(handler.hasCallbacks(tick))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `removing playing task stops playback and releases foreground and audio resources`() {
        checkTaskRemoval(pauseFirst = false)
    }

    @Test
    fun `removing paused task cancels pending release and stops service`() {
        checkTaskRemoval(pauseFirst = true)
    }

    @Test
    fun `posted error from old renderer cannot stop a new service session`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val first = BlockingOutput()
        val second = BlockingOutput()
        val outputs = LinkedBlockingQueue(listOf(first, second))
        val engine = NoisePlayer({ outputs.remove() }, { 0 }, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = ReflectionHelpers.getField<MediaSession>(service, "mediaSession")
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        try {
            session.player.play()
            assertTrue(first.writes.poll(5, TimeUnit.SECONDS) != null)
            val failedThread = ReflectionHelpers.getField<Thread>(engine, "renderThread")
            first.results.offer(-6)
            failedThread.join(5000)
            assertFalse(failedThread.isAlive)
            assertEquals(1, first.releases.get())
            // The error is posted but the service's main looper has not consumed it yet.
            session.player.stop()
            session.player.play()
            assertTrue(second.writes.poll(5, TimeUnit.SECONDS) != null)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertTrue(clock.state() is PlaybackState.Playing)
            assertFalse(ReflectionHelpers.getField<Boolean>(service, "failed"))
            assertEquals(0, second.releases.get())
        } finally {
            controller.destroy()
        }
        assertEquals(1, second.releases.get())
    }

    @Test
    fun `saved scene captures service mix and recreation restores edits in idle without changing recipe`() {
        var controller = Robolectric.buildService(PlaybackService::class.java).create()
        var service = controller.get()
        val mix = NoiseMix(NoiseType.BROWN, 0.23f, true, 0.67f, true, true)
        var clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        clock.dispatch(PlaybackCommand.UpdateMix(mix))
        service.scene("save", name = "Сон", purpose = ScenePurpose.SLEEP)
        val saved = SceneLibraryJson.decode(service.onGetSessionForTest().sessionExtras.getString(SceneLibraryJson.KEY))
        val id = checkNotNull(saved.selectedId)
        service.scene("rename", id, "Ночь")
        assertEquals("Ночь", service.onGetSessionForTest().player.mediaMetadata.title.toString())
        service.scene("favorite", id)
        // A later unsaved layer edit must not mutate the saved recipe.
        clock.dispatch(PlaybackCommand.UpdateMix(mix.copy(rainVolume = 0.1f)))
        service.scene("favorite", "builtin:quiet-focus") // persists authoritative current mix too
        assertEquals(service.getString(com.rainfold.app.R.string.scene_modified, "Ночь"),
            service.onGetSessionForTest().player.mediaMetadata.title.toString())
        controller.destroy()
        controller = Robolectric.buildService(PlaybackService::class.java).create()
        service = controller.get()
        try {
            clock = ReflectionHelpers.getField(service, "clockSession")
            val restored = SceneLibraryJson.decode(service.onGetSessionForTest().sessionExtras.getString(SceneLibraryJson.KEY))
            assertEquals(id, restored.selectedId)
            assertEquals("Ночь", restored.selected!!.name)
            assertEquals(mix, restored.selected!!.mix)
            assertEquals(setOf(id, "builtin:quiet-focus"), restored.favorites)
            assertEquals(mix.copy(rainVolume = 0.1f), clock.mix)
            assertEquals(PlaybackState.Idle, clock.state())
            assertFalse(ReflectionHelpers.getField<PowerManager.WakeLock>(service, "wakeLock").isHeld)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `scene selection copy and deletion during playback keep output deadline and timer settings`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val output = BlockingOutput()
        val creations = AtomicInteger()
        val engine = NoisePlayer({ creations.incrementAndGet(); output }, { 0 }, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = service.onGetSessionForTest()
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        clock.configure(SessionSettings(duration = 30.minutes))
        try {
            session.player.play()
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)
            val deadline = clock.deadline
            for (id in listOf("builtin:cozy-storm", "builtin:airplane-cabin")) {
                service.scene("select", id)
                assertEquals(SceneLibrary.builtIns.single { it.id == id }.mix, clock.mix)
                assertEquals(deadline, clock.deadline)
            }
            service.scene("select", "builtin:quiet-focus")
            assertEquals(deadline, clock.deadline)
            service.scene("save", name = "Work", purpose = ScenePurpose.FOCUS)
            val saved = SceneLibraryJson.decode(session.sessionExtras.getString(SceneLibraryJson.KEY))
            service.scene("copy", "builtin:rainy-window", "Rain copy")
            val copied = SceneLibraryJson.decode(session.sessionExtras.getString(SceneLibraryJson.KEY))
            assertEquals(saved.selectedId, copied.selectedId)
            assertEquals(saved.selected!!.mix, clock.mix)
            assertEquals(2, copied.custom.size)
            service.scene("delete", checkNotNull(saved.selectedId))
            assertTrue(clock.state() is PlaybackState.Playing)
            assertEquals(deadline, clock.deadline)
            assertEquals(30.minutes, clock.settings.duration)
            assertEquals(1, creations.get())
            assertEquals(0, output.releases.get())
            assertEquals(saved.selected!!.mix, clock.mix)
        } finally {
            controller.destroy()
        }
        assertEquals(1, output.releases.get())
    }

    @Test
    fun `select while paused stays silent and explicit scene play resumes remaining time`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val output = BlockingOutput()
        val engine = NoisePlayer({ output }, { 0 }, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = service.onGetSessionForTest()
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        clock.configure(SessionSettings(duration = 15.minutes))
        try {
            service.scene("select", "builtin:rainy-window")
            assertEquals(PlaybackState.Idle, clock.state())
            assertFalse(ReflectionHelpers.getField<PowerManager.WakeLock>(service, "wakeLock").isHeld)
            service.scene("play", "builtin:deep-sleep")
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)
            session.player.pause()
            val remaining = (clock.state() as PlaybackState.Paused).remaining
            service.scene("select", "builtin:rainy-window")
            assertTrue(clock.state() is PlaybackState.Paused)
            assertEquals(remaining, (clock.state() as PlaybackState.Paused).remaining)
            service.scene("play", "builtin:quiet-focus")
            assertTrue(clock.state() is PlaybackState.Playing)
            assertEquals(remaining, (clock.state() as PlaybackState.Playing).remaining)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `quick playback uses current mix and preserves an existing deadline`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val output = BlockingOutput()
        val engine = NoisePlayer({ output }, { 0 }, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = service.onGetSessionForTest()
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        clock.configure(SessionSettings(duration = 15.minutes))
        val mix = NoiseMix(NoiseType.BROWN, 0.23f)
        clock.dispatch(PlaybackCommand.UpdateMix(mix))
        try {
            assertEquals(0, service.handleQuickPlay(PlaybackService.PLAY_30_MINUTES))
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)
            assertEquals(mix, (clock.state() as PlaybackState.Playing).mix)
            assertEquals(30.minutes, clock.activeSettings.duration)
            assertEquals(30.minutes.inWholeMilliseconds, session.sessionExtras.getLong("duration"))
            val deadline = clock.deadline
            assertEquals(0, service.handleQuickPlay(PlaybackService.PLAY_LAST))
            assertEquals(0, service.handleQuickPlay(PlaybackService.PLAY_30_MINUTES))
            assertEquals(deadline, clock.deadline)
            session.player.pause()
            assertTrue(clock.state() is PlaybackState.Paused)
            assertEquals(0, service.handleQuickPlay(PlaybackService.PLAY_30_MINUTES))
            assertTrue(clock.state() is PlaybackState.Paused)
            assertEquals(0, service.handleQuickPlay(PlaybackService.PLAY_LAST))
            assertTrue(clock.state() is PlaybackState.Playing)
            assertEquals(15.minutes, clock.settings.duration)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `cabin migration preserves deliberate white noise edits on later starts`() {
        val legacyMix = NoiseMix(NoiseType.WHITE, 0.35f)
        val library = SceneLibrary().select("builtin:airplane-cabin")
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("playback", Context.MODE_PRIVATE)
        preferences.edit().putString(SceneLibraryJson.KEY, SceneLibraryJson.encode(library))
            .putString("noise", legacyMix.noiseType.name).putFloat("volume", legacyMix.noiseVolume).apply()

        val first = Robolectric.buildService(PlaybackService::class.java).create()
        val service = first.get()
        val session = service.onGetSessionForTest()
        val connection = MediaController.Builder(service, session.token).buildAsync()
        val looper = shadowOf(Looper.getMainLooper())
        try {
            looper.idle()
            val controller = connection.get(5, TimeUnit.SECONDS)
            assertEquals(library.selected!!.mix, controller.sessionExtras.readMix())
            val result = controller.sendCustomCommand(SessionCommand(PlaybackService.UPDATE, Bundle.EMPTY), Bundle().apply {
                putMix(legacyMix)
            })
            looper.idle()
            assertEquals(SessionResult.RESULT_SUCCESS, result.get(5, TimeUnit.SECONDS).resultCode)
            assertEquals(legacyMix, controller.sessionExtras.readMix())
        } finally {
            MediaController.releaseFuture(connection)
            first.destroy()
        }

        val restarted = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            assertEquals(legacyMix, restarted.get().onGetSessionForTest().sessionExtras.readMix())
        } finally {
            restarted.destroy()
        }
    }

    @Test
    fun `duckable focus loss keeps the session clock and output running`() {
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val output = BlockingOutput()
        val engine = NoisePlayer({ output }, SystemClock::elapsedRealtime, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        try {
            clock.configure(SessionSettings(duration = 30.minutes))
            service.onGetSessionForTest().player.play()
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)

            val audioManager = shadowOf(service.getSystemService(AudioManager::class.java))
            val focusRequest = audioManager.lastAudioFocusRequest
            assertFalse(focusRequest.audioFocusRequest.willPauseWhenDucked())
            val remaining = (clock.state() as PlaybackState.Playing).remaining
            focusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

            assertTrue((clock.state() as PlaybackState.Playing).remaining!! < remaining!!)
            assertEquals(0, output.releases.get())
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun `seeking reuses the output and seeking to end releases a session paused by audio focus loss`() {
        val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        val service = serviceController.get()
        val output = BlockingOutput()
        val creations = AtomicInteger()
        val engine = NoisePlayer({ creations.incrementAndGet(); output }, SystemClock::elapsedRealtime, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = service.onGetSessionForTest()
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        val connection = MediaController.Builder(service, session.token).buildAsync()
        val mainLooper = shadowOf(Looper.getMainLooper())
        try {
            mainLooper.idle()
            val controller = connection.get(5, TimeUnit.SECONDS)
            val seekCommand = SessionCommand(PlaybackService.SEEK_SESSION, Bundle.EMPTY)
            fun seek(fraction: Float): Int {
                val result = controller.sendCustomCommand(seekCommand, Bundle().apply {
                    putFloat(PlaybackService.SEEK_FRACTION, fraction)
                })
                mainLooper.idle()
                return result.get(5, TimeUnit.SECONDS).resultCode
            }

            clock.configure(SessionSettings(duration = 30.minutes))
            session.player.play()
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)
            assertEquals(SessionError.ERROR_BAD_VALUE, seek(Float.NaN))
            assertEquals(SessionResult.RESULT_SUCCESS, seek(.5f))
            assertEquals(15.minutes.inWholeMilliseconds, controller.sessionExtras.getLong("remaining"))
            assertEquals(30.minutes.inWholeMilliseconds, controller.sessionExtras.getLong("timedSessionLength"))
            assertEquals(1, creations.get())

            val audioManager = shadowOf(service.getSystemService(AudioManager::class.java))
            val focusRequest = audioManager.lastAudioFocusRequest
            focusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            mainLooper.idleFor(Duration.ofMillis(200))
            assertEquals(1, output.releases.get())
            assertTrue(ReflectionHelpers.getField<Boolean>(service, "focusRequested"))
            assertEquals(SessionResult.RESULT_SUCCESS, seek(.75f))
            assertEquals("paused", controller.sessionExtras.getString("status"))
            assertEquals(7.5.minutes.inWholeMilliseconds, controller.sessionExtras.getLong("remaining"))
            assertEquals(1, creations.get())

            assertEquals(SessionResult.RESULT_SUCCESS, seek(1f))
            assertEquals("idle", controller.sessionExtras.getString("status"))
            mainLooper.idleFor(Duration.ofMillis(200))
            assertEquals(focusRequest.audioFocusRequest, audioManager.lastAbandonedAudioFocusRequest)
            assertFalse(ReflectionHelpers.getField<Boolean>(service, "focusRequested"))
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            MediaController.releaseFuture(connection)
            serviceController.destroy()
        }
    }

    private fun PlaybackService.onGetSessionForTest(): MediaSession = ReflectionHelpers.getField(this, "mediaSession")

    private fun PlaybackService.scene(operation: String, id: String? = null, name: String? = null, purpose: ScenePurpose? = null) {
        handleSceneCommand(Bundle().apply {
            putString("operation", operation)
            putString("id", id)
            putString("name", name)
            putString("purpose", purpose?.name)
        })
    }

    private fun checkTaskRemoval(pauseFirst: Boolean) {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        val output = BlockingOutput()
        val engine = NoisePlayer({ output }, { 0 }, {}, {}, { FloatArray(48_000) })
        ReflectionHelpers.setField(service, "engine\$delegate", lazyOf(engine))
        val session = ReflectionHelpers.getField<MediaSession>(service, "mediaSession")
        val clock = ReflectionHelpers.getField<PlaybackSession>(service, "clockSession")
        val wakeLock = ReflectionHelpers.getField<PowerManager.WakeLock>(service, "wakeLock")
        try {
            session.player.play()
            assertTrue(output.writes.poll(5, TimeUnit.SECONDS) != null)
            assertTrue(clock.state() is PlaybackState.Playing)
            assertTrue(wakeLock.isHeld)
            if (pauseFirst) session.player.pause()
            service.onTaskRemoved(Intent())
            assertEquals(PlaybackState.Idle, clock.state())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertEquals(1, output.releases.get())
            assertFalse(wakeLock.isHeld)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertTrue(shadowOf(service).isForegroundStopped)
        } finally {
            controller.destroy()
        }
        assertEquals(1, output.releases.get())
    }

    private class BlockingOutput : AudioOutput {
        override val bufferSizeInFrames = 1024
        override val playbackHeadPosition = 0
        override val underrunCount = 0
        val writes = LinkedBlockingQueue<Unit>()
        val results = LinkedBlockingQueue<Int>()
        val releases = AtomicInteger()
        override fun play() {}
        override fun write(buffer: FloatArray, offset: Int, size: Int): Int {
            writes.offer(Unit)
            return checkNotNull(results.poll(5, TimeUnit.SECONDS))
        }
        override fun pause() { results.offer(0) }
        override fun release() { releases.incrementAndGet() }
    }
}