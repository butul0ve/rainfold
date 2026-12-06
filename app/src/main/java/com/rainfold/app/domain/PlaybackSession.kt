package com.rainfold.app.domain

import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Without a duration or end time the session is endless. Fades belong to the audio renderer. */
data class SessionSettings(
    val duration: Duration? = null,
    val fadeIn: Duration = Duration.ZERO,
    val fadeOut: Duration = Duration.ZERO,
    val mode: SessionMode = SessionMode.CUSTOM,
    val endAtMinute: Int? = null,
    val completionCue: Boolean = false,
    val breakDuration: Duration = Duration.ZERO,
) {
    init {
        require(duration == null || (duration.isFinite() && duration > Duration.ZERO))
        require(fadeIn.isFinite() && fadeIn >= Duration.ZERO)
        require(fadeOut.isFinite() && fadeOut >= Duration.ZERO)
        require(endAtMinute == null || (endAtMinute in 0..1439 && mode == SessionMode.SLEEP && duration == null))
        require(breakDuration.isFinite() && breakDuration >= Duration.ZERO && breakDuration <= 15.minutes)
    }
}

sealed interface PlaybackCommand {
    data class Configure(val settings: SessionSettings) : PlaybackCommand
    data object Play : PlaybackCommand
    data class PlayFor(val duration: Duration) : PlaybackCommand {
        init { require(duration.isFinite() && duration > Duration.ZERO) }
    }
    data object Pause : PlaybackCommand
    data object Resume : PlaybackCommand
    data object Stop : PlaybackCommand
    data class Seek(val fraction: Float) : PlaybackCommand {
        init { require(fraction in 0f..1f) }
    }
    data class UpdateMix(val mix: NoiseMix) : PlaybackCommand
}

data class PlaybackTransition(val previous: PlaybackState, val next: PlaybackState)
data class SessionCompletion(val settings: SessionSettings, val deadline: Duration)

/** Duration timers exclude pauses; end-time sessions keep their fixed monotonic deadline. */
class PlaybackSession(
    private val wallNow: () -> ZonedDateTime = { ZonedDateTime.now() },
    private val now: () -> Duration,
) {
    var mix: NoiseMix = NoiseMix()
        private set
    var settings: SessionSettings = SessionSettings()
        private set
    private var sessionSettings: SessionSettings? = null
    val activeSettings: SessionSettings get() = sessionSettings ?: settings
    private var status = Status.IDLE
    private var elapsed = Duration.ZERO
    private var startedAt = Duration.ZERO
    private var fixedDeadline: Duration? = null
    private var startedWithLength: Duration? = null

    /** Initial countdown length for UI progress; fixed-end sessions use the resolved deadline. */
    val timedSessionLength: Duration?
        get() = if (status == Status.IDLE) null else startedWithLength
    private var completion: SessionCompletion? = null
    val hasCompletion: Boolean get() = completion != null

    /** Expiry is latched even when a metadata read observes it before the service tick. */
    fun takeCompletion(): SessionCompletion? = completion.also { completion = null }

    /** Absolute monotonic deadline, shared with the renderer without adding command setup time. */
    val deadline: Duration?
        get() = if (status == Status.PLAYING) fixedDeadline ?: activeSettings.duration?.let { startedAt + it - elapsed } else null

    fun configure(settings: SessionSettings) {
        check(status == Status.IDLE)
        this.settings = settings
    }

    fun state(): PlaybackState = state(now())

    private fun state(at: Duration): PlaybackState {
        val played = elapsed + if (status == Status.PLAYING) at - startedAt else Duration.ZERO
        val remaining = fixedDeadline?.let { (it - at).coerceAtLeast(Duration.ZERO) }
            ?: activeSettings.duration?.let { (it - played).coerceAtLeast(Duration.ZERO) }
        if (status != Status.IDLE && remaining == Duration.ZERO &&
            (status == Status.PLAYING || fixedDeadline != null)) {
            completion = SessionCompletion(activeSettings,
                fixedDeadline ?: (startedAt + checkNotNull(activeSettings.duration) - elapsed))
            stop()
        }
        return when (status) {
            Status.IDLE -> PlaybackState.Idle
            Status.PLAYING -> PlaybackState.Playing(mix, remaining)
            Status.PAUSED -> PlaybackState.Paused(mix, remaining)
        }
    }

    fun dispatch(command: PlaybackCommand): PlaybackState = transition(command).next

    /** Expiry and the command share one clock reading, including at the exact deadline. */
    fun transition(command: PlaybackCommand): PlaybackTransition {
        val at = now()
        val previous = state(at)
        when (command) {
            is PlaybackCommand.Configure -> if (status == Status.IDLE) configure(command.settings)

            PlaybackCommand.Play, is PlaybackCommand.PlayFor -> if (status == Status.IDLE) {
                sessionSettings = if (command is PlaybackCommand.PlayFor)
                    settings.copy(duration = command.duration, endAtMinute = null) else null
                elapsed = Duration.ZERO
                startedAt = at
                fixedDeadline = activeSettings.endAtMinute?.let { at + LocalSessionTime.until(it, wallNow()) }
                startedWithLength = fixedDeadline?.minus(at) ?: activeSettings.duration
                status = Status.PLAYING
            }

            PlaybackCommand.Pause -> if (status == Status.PLAYING) {
                elapsed += at - startedAt
                status = Status.PAUSED
            }

            PlaybackCommand.Resume -> if (status == Status.PAUSED) {
                startedAt = at
                status = Status.PLAYING
            }

            PlaybackCommand.Stop -> stop()

            is PlaybackCommand.Seek -> if (status != Status.IDLE) {
                activeSettings.duration?.let { duration ->
                    elapsed = duration * command.fraction.toDouble()
                    startedAt = at
                    // Dragging to the end is a manual stop without a Focus completion.
                    if (elapsed == duration) stop()
                }
            }

            is PlaybackCommand.UpdateMix -> mix = command.mix
        }
        return PlaybackTransition(previous, state(at))
    }

    private fun stop() {
        status = Status.IDLE
        elapsed = Duration.ZERO
        fixedDeadline = null
        sessionSettings = null
    }

    private enum class Status { IDLE, PLAYING, PAUSED }
}