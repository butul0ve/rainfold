package com.rainfold.app.domain

import kotlin.time.Duration

enum class NoiseType {
    WHITE,
    PINK,
    BROWN,
    CABIN,
}

data class NoiseMix(
    val noiseType: NoiseType = NoiseType.PINK,
    val noiseVolume: Float = 0.5f,
    val rainEnabled: Boolean = false,
    val rainVolume: Float = 0.3f,
    val noiseMuted: Boolean = false,
    val rainMuted: Boolean = false,
) {
    init {
        require(noiseVolume.isFinite() && noiseVolume in 0f..1f)
        require(rainVolume.isFinite() && rainVolume in 0f..1f)
    }
}

sealed interface PlaybackState {
    data object Idle : PlaybackState

    data class Playing(
        val mix: NoiseMix,
        val remaining: Duration?,
    ) : PlaybackState

    data class Paused(
        val mix: NoiseMix,
        val remaining: Duration?,
    ) : PlaybackState
}

data class PlaybackSnapshot(
    val mix: NoiseMix = NoiseMix(),
    val playback: PlaybackState = PlaybackState.Idle,
    val audioFailed: Boolean = false,
)

/** Elapsed fraction of a timed session, not a seek position in the looping audio. */
internal fun timedSessionProgress(total: Duration?, remaining: Duration?): Float? {
    if (total == null || !total.isFinite() || total <= Duration.ZERO || remaining == null || !remaining.isFinite()) {
        return null
    }
    return (1.0 - remaining / total).toFloat().coerceIn(0f, 1f)
}