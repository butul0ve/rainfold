package com.rainfold.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.rainfold.app.domain.NoiseMix
import com.rainfold.app.domain.SceneLibrary
import com.rainfold.app.domain.ScenePurpose
import com.rainfold.app.domain.SoundScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneAtmosphereTest {
    @Test
    fun `each built-in scene has a distinct palette`() {
        val palettes = SceneLibrary.builtIns.map { SceneAtmosphere.forScene(it) }
        assertEquals(SceneLibrary.builtIns.size, palettes.toSet().size)
        assertEquals(SceneAtmosphere.WINDOW, SceneAtmosphere.forScene(SceneLibrary.builtIns.first {
            it.id == "builtin:rainy-window"
        }))
    }

    @Test
    fun `custom scenes follow their purpose not their name or active layers`() {
        val scene = SoundScene("user:test", "Rainy Window", NoiseMix(), ScenePurpose.FOCUS)
        assertEquals(SceneAtmosphere.QUIET_FOCUS, SceneAtmosphere.forScene(scene))
        assertEquals(SceneAtmosphere.DEEP_SLEEP, SceneAtmosphere.forScene(scene.copy(purpose = ScenePurpose.SLEEP)))
        assertEquals(SceneAtmosphere.CUSTOM, SceneAtmosphere.forScene(null))
    }

    @Test
    fun `text and controls remain readable in every scene palette`() {
        fun ratio(light: Color, dark: Color): Float = (light.luminance() + .05f) / (dark.luminance() + .05f)
        SceneAtmosphere.entries.forEach { palette ->
            assertTrue(palette.name, ratio(palette.accent, palette.surface) >= 4.5f)
            assertTrue(palette.name, ratio(NightWindowInk, palette.sky) >= 4.5f)
            assertTrue(palette.name, ratio(NightWindowQuietInk, palette.sky) >= 4.5f)
        }
    }
}