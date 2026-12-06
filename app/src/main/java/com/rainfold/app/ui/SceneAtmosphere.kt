package com.rainfold.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import com.rainfold.app.domain.ScenePurpose
import com.rainfold.app.domain.SoundScene

internal val NightWindowInk = Color(0xFFF2F6F4)
internal val NightWindowQuietInk = Color(0xFFC4D1D0)

internal enum class SceneAtmosphere(
    val surface: Color,
    val sky: Color,
    val horizon: Color,
    val accent: Color,
    val rain: Boolean = false,
) {
    WINDOW(Color(0xFF111D22), Color(0xFF183D42), Color(0xFF42786D), Color(0xFFBFEFD7), true),
    DEEP_SLEEP(Color(0xFF161A2A), Color(0xFF222A54), Color(0xFF44588A), Color(0xFFCFD8FF)),
    QUIET_FOCUS(Color(0xFF222033), Color(0xFF41385D), Color(0xFF6D5388), Color(0xFFE5D3FF)),
    STORM(Color(0xFF151B25), Color(0xFF2C3A4B), Color(0xFF52657F), Color(0xFFCBDEFF), true),
    CABIN(Color(0xFF251E1A), Color(0xFF4C3329), Color(0xFF8A6249), Color(0xFFFFDBB7)),
    CUSTOM(Color(0xFF182327), Color(0xFF253E45), Color(0xFF4B6D75), Color(0xFFC9E9EC)),
    ;

    companion object {
        fun forScene(scene: SoundScene?): SceneAtmosphere = when (scene?.id) {
            "builtin:rainy-window" -> WINDOW
            "builtin:deep-sleep" -> DEEP_SLEEP
            "builtin:quiet-focus" -> QUIET_FOCUS
            "builtin:cozy-storm" -> STORM
            "builtin:airplane-cabin" -> CABIN
            else -> when (scene?.purpose) {
                ScenePurpose.SLEEP -> DEEP_SLEEP
                ScenePurpose.FOCUS -> QUIET_FOCUS
                null -> CUSTOM
            }
        }
    }
}

/** Local, static artwork. The color changes with the scene, not with playback or the timer. */
@Composable
internal fun NightWindow(
    atmosphere: SceneAtmosphere,
    modifier: Modifier = Modifier,
    amoled: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val bottom = if (amoled) Color.Black else atmosphere.surface
    Box(modifier.clip(RoundedCornerShape(28.dp)).background(atmosphere.sky)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawRect(Brush.linearGradient(listOf(atmosphere.sky, atmosphere.horizon, bottom)))
            val moon = Offset(w * .77f, h * .29f)
            drawCircle(atmosphere.accent.copy(alpha = .14f), w * .17f, moon)
            drawCircle(atmosphere.accent.copy(alpha = .54f), w * .108f, moon)
            repeat(3) { i ->
                val y = h * (.55f + i * .12f)
                val ridge = Path().apply {
                    moveTo(0f, y)
                    cubicTo(w * .19f, y - h * .32f, w * .34f, y + h * .09f, w * .52f, y - h * .09f)
                    cubicTo(w * .70f, y - h * .26f, w * .85f, y - h * .13f, w, y + h * .03f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(ridge, bottom.copy(alpha = .24f + i * .16f))
            }
            if (atmosphere.rain) repeat(75) { i ->
                val x = ((i * 137 + 19) % 443) * w / 443
                val y = ((i * 97 + 37) % 317) * h / 317
                drawLine(atmosphere.accent.copy(alpha = .12f + (i % 4) * .06f),
                    Offset(x, y), Offset(x - 3.dp.toPx(), y + (5 + i % 11).dp.toPx()), .65.dp.toPx())
            }
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, bottom.copy(alpha = .55f), bottom)))
            val frame = atmosphere.accent.copy(alpha = .21f)
            drawLine(frame, Offset(w * .25f, 0f), Offset(w * .25f, h), 1.dp.toPx())
            drawLine(frame, Offset(w * .74f, 0f), Offset(w * .74f, h), 1.dp.toPx())
            drawLine(frame, Offset(0f, h * .56f), Offset(w, h * .56f), 1.dp.toPx())
        }
        content()
    }
}