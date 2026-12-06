package com.rainfold.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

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
        assertEquals(PlaybackState.Playing(session.mix, null), session.dispatch(PlaybackCommand.Seek(.5f)))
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
        session.dispatch(PlaybackCommand.Seek(.75f))
        assertEquals(.25f, progress())
        now += 15.minutes
        assertEquals(.5f, progress())
        now += 30.minutes
        assertNull(progress())
        assertNull(session.timedSessionLength)
    }

    @Test
    fun `seeking changes a countdown during playback and pause`() {
        session.configure(SessionSettings(duration = 15.minutes))
        session.dispatch(PlaybackCommand.PlayFor(30.minutes))
        now += 3.minutes
        assertEquals(PlaybackState.Playing(session.mix, 7.5.minutes), session.dispatch(PlaybackCommand.Seek(.75f)))
        assertEquals(now + 7.5.minutes, session.deadline)
        now += 1.minutes
        assertEquals(PlaybackState.Playing(session.mix, 6.5.minutes), session.state())
        assertEquals(PlaybackState.Playing(session.mix, 22.5.minutes), session.dispatch(PlaybackCommand.Seek(.25f)))
        session.dispatch(PlaybackCommand.Pause)
        now += 5.minutes
        assertEquals(PlaybackState.Paused(session.mix, 30.minutes), session.dispatch(PlaybackCommand.Seek(0f)))
        assertNull(session.deadline)
        now += 10.minutes
        assertEquals(0f, progress())
        assertEquals(PlaybackState.Playing(session.mix, 30.minutes), session.dispatch(PlaybackCommand.Resume))
        assertEquals(now + 30.minutes, session.deadline)
        assertEquals(15.minutes, session.settings.duration)
    }

    @Test
    fun `seeking to the end stops a paused Focus session without completing it`() {
        session.configure(SessionMode.FOCUS.defaults())
        session.dispatch(PlaybackCommand.Play)
        session.dispatch(PlaybackCommand.Pause)
        assertEquals(PlaybackState.Idle, session.dispatch(PlaybackCommand.Seek(1f)))
        assertNull(session.takeCompletion())
        assertNull(progress())
    }

    @Test
    fun `seeking at expiry cannot restart the expired session`() {
        session.configure(SessionSettings(duration = 15.minutes))
        session.dispatch(PlaybackCommand.Play)
        now += 15.minutes
        assertEquals(PlaybackState.Idle, session.dispatch(PlaybackCommand.Seek(0f)))
        assertEquals(now, session.takeCompletion()?.deadline)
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