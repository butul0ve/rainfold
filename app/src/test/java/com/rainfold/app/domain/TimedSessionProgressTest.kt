package com.rainfold.app.domain

import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimedSessionProgressTest {
    private var now = Duration.ZERO
    private val wall = ZonedDateTime.parse("2026-12-06T22:00:00+03:00")
    private val session = PlaybackSession(wallNow = { wall }, now = { now })

    private fun progress(): Float? {
        val remaining = when (val state = session.state()) {
            is PlaybackState.Playing -> state.remaining
            is PlaybackState.Paused -> state.remaining
            PlaybackState.Idle -> null
        }
        return timedSessionProgress(session.timedSessionLength, remaining)
    }

    @Test
    fun `idle and unlimited sessions have no determinate progress`() {
        session.configure(SessionSettings(duration = 15.minutes))
        assertNull(progress())
        session.configure(SessionSettings())
        session.dispatch(PlaybackCommand.Play)
        now += 10.minutes
        assertNull(progress())
    }

    @Test
    fun `duration and one-off progress excludes pauses and resets on stop`() {
        session.configure(SessionSettings(duration = 15.minutes))
        session.dispatch(PlaybackCommand.PlayFor(30.minutes))
        assertEquals(0f, progress())
        now += 6.minutes
        assertEquals(.2f, progress())
        session.dispatch(PlaybackCommand.Pause)
        now += 5.minutes
        assertEquals(.2f, progress())
        session.dispatch(PlaybackCommand.Resume)
        now += 9.minutes
        assertEquals(.5f, progress())
        session.dispatch(PlaybackCommand.Stop)
        assertNull(progress())
        session.dispatch(PlaybackCommand.Play)
        assertEquals(15.minutes, session.timedSessionLength)
        assertEquals(0f, progress())
    }

    @Test
    fun `fixed end progress tracks the original deadline even while paused`() {
        session.configure(SessionSettings(mode = SessionMode.SLEEP, endAtMinute = 23 * 60))
        session.dispatch(PlaybackCommand.Play)
        assertEquals(60.minutes, session.timedSessionLength)
        assertEquals(0f, progress())
        now += 15.minutes
        session.dispatch(PlaybackCommand.Pause)
        assertEquals(.25f, progress())
        now += 15.minutes
        assertEquals(.5f, progress())
        now += 30.minutes
        assertNull(progress())
        assertNull(session.timedSessionLength)
    }

    @Test
    fun `fraction clamps limits and rejects a missing or invalid total`() {
        assertEquals(0f, timedSessionProgress(15.minutes, 20.minutes))
        assertEquals(1f, timedSessionProgress(15.minutes, Duration.ZERO))
        assertEquals(1f, timedSessionProgress(15.minutes, -1.minutes))
        assertNull(timedSessionProgress(null, 10.minutes))
        assertNull(timedSessionProgress(Duration.ZERO, 10.minutes))
        assertNull(timedSessionProgress(15.minutes, null))
    }
}