package com.rainfold.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rainfold.app.R
import com.rainfold.app.domain.PlaybackState
import com.rainfold.app.domain.SessionMode
import com.rainfold.app.domain.timedSessionProgress
import com.rainfold.app.localization.AppLanguage
import com.rainfold.app.updates.installedFromPlay
import kotlin.math.roundToInt
import kotlin.time.Duration

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun NightWindowPlayer(
    state: PlaybackScreenState,
    atmosphere: SceneAtmosphere,
    title: String,
    layers: String,
    currentLanguage: AppLanguage,
    optionsOpen: Boolean,
    scenesOpen: Boolean,
    onOptions: (Boolean) -> Unit,
    onLanguage: () -> Unit,
    onUpdates: () -> Unit,
    onAmoled: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Float) -> Unit,
    onTimer: () -> Unit,
    onMix: () -> Unit,
    onScenes: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val remaining = when (val playback = state.playback) {
        is PlaybackState.Playing -> playback.remaining
        is PlaybackState.Paused -> playback.remaining
        PlaybackState.Idle -> null
    }
    val progress = timedSessionProgress(state.timedSessionLength, remaining)
    val seekableProgress = progress?.takeIf { state.connected && state.settings.duration != null }
    var pendingSeek by remember(seekableProgress != null, state.timedSessionLength) { mutableStateOf<Float?>(null) }
    val previewRemaining = pendingSeek?.let { state.timedSessionLength?.times(1.0 - it) }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        val compactHeight = maxHeight < 320.dp + 64.dp * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)
        Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            if (compactHeight) {
                PlayerTransport(state, onToggle, onStop)
            } else {
                PlayerHeader(currentLanguage, state.amoled, optionsOpen, onOptions, onLanguage, onUpdates, onAmoled)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val artHeight = ((maxWidth - 36.dp) * .86f).coerceIn(200.dp, 320.dp)
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                        .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                ) {
                    if (compactHeight) {
                        PlayerHeader(currentLanguage, state.amoled, optionsOpen, onOptions, onLanguage, onUpdates, onAmoled)
                        PlayerSettings(state, onTimer, onMix)
                    }
                    NightWindow(atmosphere, Modifier.fillMaxWidth(), state.amoled) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = artHeight).padding(20.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                stringResource(R.string.current_scene).uppercase(),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.onSurface,
                            )
                            Column {
                                Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                if (layers.isNotEmpty()) Text(
                                    layers,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    val waveformModifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 48.dp)
                    val accessibleProgress = (pendingSeek ?: progress)?.let { fraction ->
                        val percent = (fraction * 100).roundToInt()
                        // Only report range changes when the spoken percentage changes.
                        waveformModifier.labeledProgress(
                            stringResource(R.string.player_session_progress),
                            stringResource(R.string.percent_value, percent),
                        ).semantics {
                            progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
                        }
                    } ?: waveformModifier
                    if (seekableProgress != null) {
                        Slider(
                            value = pendingSeek ?: seekableProgress,
                            onValueChange = { pendingSeek = it },
                            onValueChangeFinished = {
                                pendingSeek?.let(onSeek)
                                pendingSeek = null
                            },
                            modifier = accessibleProgress,
                            thumb = { Box(Modifier.size(12.dp).background(colors.primary, CircleShape)) },
                            track = { WaveformTrack(it.value, Modifier.fillMaxWidth()) },
                        )
                    } else {
                        Box(accessibleProgress, contentAlignment = Alignment.Center) {
                            WaveformTrack(progress ?: 0f, Modifier.fillMaxWidth())
                        }
                    }
                    SessionReadout(state, previewRemaining ?: remaining)
                    if (state.sceneError) Text(
                        stringResource(R.string.scene_library_error), color = colors.error,
                        textAlign = TextAlign.Center,
                    )
                    if (state.audioFailed) Text(
                        stringResource(R.string.audio_error), color = colors.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (!compactHeight) {
                PlayerTransport(state, onToggle, onStop)
                PlayerSettings(state, onTimer, onMix,
                    Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 12.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.outlineVariant)
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                PlayerTab(
                    stringResource(R.string.player_tab), PlayerIcon.Player, selected = !scenesOpen,
                    onClick = { onScenes(false) }, modifier = Modifier.weight(1f),
                )
                PlayerTab(
                    stringResource(R.string.scenes), PlayerIcon.Scenes, selected = scenesOpen,
                    onClick = { onScenes(true) }, modifier = Modifier.weight(1f), enabled = state.connected,
                )
            }
        }
    }
}

@Composable
private fun PlayerHeader(
    currentLanguage: AppLanguage,
    amoled: Boolean,
    optionsOpen: Boolean,
    onOptions: (Boolean) -> Unit,
    onLanguage: () -> Unit,
    onUpdates: () -> Unit,
    onAmoled: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.app_name).lowercase(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Box {
            val optionsLabel = stringResource(R.string.player_options)
            IconButton(onClick = { onOptions(true) }) {
                Canvas(Modifier.size(24.dp).semantics { contentDescription = optionsLabel }) {
                    listOf(.25f, .5f, .75f).forEach { x ->
                        drawCircle(colors.onSurface, 1.8.dp.toPx(), Offset(size.width * x, center.y))
                    }
                }
            }
            DropdownMenu(expanded = optionsOpen, onDismissRequest = { onOptions(false) }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.language_setting, currentLanguage.nativeName)) },
                    onClick = { onOptions(false); onLanguage() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.amoled_theme)) },
                    trailingIcon = {
                        Switch(checked = amoled, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                    },
                    onClick = onAmoled,
                    modifier = Modifier.semantics {
                        role = Role.Switch
                        toggleableState = ToggleableState(amoled)
                    },
                )
                val context = LocalContext.current
                if (remember(context) { context.installedFromPlay() }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.check_updates)) },
                        onClick = { onOptions(false); onUpdates() },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSettings(
    state: PlaybackScreenState,
    onTimer: () -> Unit,
    onMix: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val timerLabel = state.settings.endAtMinute?.let {
            stringResource(R.string.end_at_value, it / 60, it % 60)
        } ?: state.settings.duration?.let {
            stringResource(R.string.minutes_value, it.inWholeMinutes)
        } ?: stringResource(R.string.timer)
        val timerDescription = stringResource(R.string.timer)
        PlayerPill(timerLabel, PlayerIcon.Timer, onTimer, state.connected, timerDescription)
        PlayerPill(stringResource(R.string.player_mixer), PlayerIcon.Mix, onMix, state.connected)
    }
}

@Composable
private fun SessionReadout(state: PlaybackScreenState, remaining: Duration?) {
    val colors = MaterialTheme.colorScheme
    val status = when (state.playback) {
        is PlaybackState.Playing -> if (remaining != null) R.string.player_time_left else R.string.playing
        is PlaybackState.Paused -> R.string.paused
        PlaybackState.Idle -> R.string.ready
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (remaining != null) {
            val seconds = (remaining.inWholeMilliseconds + 999) / 1000
            val clock = if (seconds >= 3600) {
                stringResource(R.string.player_clock_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
            } else {
                stringResource(R.string.player_clock, seconds / 60, seconds % 60)
            }
            Text(clock, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        }
        Text(stringResource(status), color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (state.playback is PlaybackState.Idle && state.breakRemaining != null &&
            state.settings.mode == SessionMode.FOCUS) {
            Text(sessionTimeLabel(state), color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

// Decorative profile from the Night Window concept. The elapsed color represents timer progress.
private val sessionWave = intArrayOf(
    5, 13, 19, 21, 18, 13, 7, 6, 12, 17, 18, 16, 10, 4, 9, 18,
    23, 23, 18, 11, 6, 6, 11, 16, 18, 18, 14, 9, 5, 5, 8, 11,
    12, 9, 6, 14, 20, 23, 21, 15, 7, 14, 16, 15, 10, 6, 5, 7,
)

@Composable
private fun WaveformTrack(progress: Float, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.height(28.dp)) {
        val step = size.width / sessionWave.size
        val bar = minOf(2.dp.toPx(), step * .52f)
        val corner = CornerRadius(bar / 2)
        val limit = size.width * progress
        sessionWave.forEachIndexed { index, value ->
            val h = size.height * value / 28f
            val origin = Offset(step * (index + .5f) - bar / 2, (size.height - h) / 2)
            drawRoundRect(colors.outlineVariant, origin, Size(bar, h), corner)
            if (limit > origin.x) clipRect(right = limit) {
                drawRoundRect(colors.primary, origin, Size(bar, h), corner)
            }
        }
    }
}

@Composable
private fun PlayerTransport(state: PlaybackScreenState, onToggle: () -> Unit, onStop: () -> Unit) {
    val playing = state.playback is PlaybackState.Playing
    val playbackLabel = stringResource(when (state.playback) {
        is PlaybackState.Playing -> R.string.pause
        is PlaybackState.Paused -> R.string.resume
        PlaybackState.Idle -> R.string.play
    })
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
    ) {
        val stopLabel = stringResource(R.string.stop_session)
        FilledTonalIconButton(onClick = onStop, enabled = state.connected && state.playback !is PlaybackState.Idle) {
            PlayerGlyph(PlayerIcon.Stop, label = stopLabel)
        }
        FilledIconButton(onClick = onToggle, enabled = state.connected, modifier = Modifier.size(66.dp)) {
            PlayerGlyph(if (playing) PlayerIcon.Pause else PlayerIcon.Play, label = playbackLabel, modifier = Modifier.size(26.dp))
        }
        Box(Modifier.size(48.dp))
    }
}

@Composable
private fun PlayerPill(label: String, icon: PlayerIcon, onClick: () -> Unit, enabled: Boolean, description: String? = null) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceContainerHigh, contentColor = colors.onSurface),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayerGlyph(icon, label = description?.takeIf { it != label }, modifier = Modifier.size(18.dp))
            Text(label)
        }
    }
}

@Composable
private fun PlayerTab(
    label: String,
    icon: PlayerIcon,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val color = when {
        !enabled -> colors.onSurfaceVariant.copy(alpha = .38f)
        selected -> colors.primary
        else -> colors.onSurfaceVariant
    }
    Column(
        modifier.heightIn(min = 62.dp).selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        PlayerGlyph(icon, tint = color)
        Text(
            label, color = color, style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

private enum class PlayerIcon { Player, Scenes, Timer, Mix, Play, Pause, Stop }

@Composable
private fun PlayerGlyph(
    icon: PlayerIcon,
    label: String? = null,
    tint: Color = androidx.compose.material3.LocalContentColor.current,
    modifier: Modifier = Modifier.size(22.dp),
) {
    Canvas(if (label == null) modifier else modifier.semantics { contentDescription = label }) {
        val w = size.width / 24f
        val h = size.height / 24f
        val stroke = Stroke(width = 1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun path(vararg points: Int, closed: Boolean = false): Path = Path().apply {
            moveTo(points[0] * w, points[1] * h)
            for (i in 2 until points.size step 2) lineTo(points[i] * w, points[i + 1] * h)
            if (closed) close()
        }
        when (icon) {
            PlayerIcon.Player -> drawPath(path(2, 13, 6, 13, 9, 6, 12, 19, 16, 4, 19, 13, 22, 13), tint, style = stroke)
            PlayerIcon.Scenes -> {
                drawPath(path(3, 8, 21, 8, 21, 20, 3, 20, closed = true), tint, style = stroke)
                drawPath(path(6, 4, 18, 4), tint, style = stroke)
            }
            PlayerIcon.Timer -> {
                drawCircle(tint, radius = 9f * w, style = stroke)
                drawPath(path(12, 7, 12, 12, 16, 14), tint, style = stroke)
            }
            PlayerIcon.Mix -> {
                drawPath(path(3, 7, 21, 7), tint, style = stroke)
                drawPath(path(3, 17, 21, 17), tint, style = stroke)
                drawPath(path(9, 3, 9, 11), tint, style = stroke)
                drawPath(path(15, 13, 15, 21), tint, style = stroke)
            }
            PlayerIcon.Play -> drawPath(path(7, 4, 20, 12, 7, 20, closed = true), tint)
            PlayerIcon.Pause -> {
                drawRoundRect(tint, Offset(6 * w, 4 * h), Size(4 * w, 16 * h), CornerRadius(w))
                drawRoundRect(tint, Offset(14 * w, 4 * h), Size(4 * w, 16 * h), CornerRadius(w))
            }
            PlayerIcon.Stop -> drawRoundRect(tint, Offset(6 * w, 6 * h), Size(12 * w, 12 * h), CornerRadius(2 * w))
        }
    }
}