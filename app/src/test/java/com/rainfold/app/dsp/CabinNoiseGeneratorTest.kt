package com.rainfold.app.dsp

import com.rainfold.app.domain.MixPreferences
import com.rainfold.app.domain.NoiseMix
import com.rainfold.app.domain.NoiseType
import com.rainfold.app.domain.SceneLibrary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CabinNoiseGeneratorTest {
    @Test
    fun `cabin sound is repeatable bounded and audible`() {
        val cabin = CabinNoiseGenerator()
        val twin = CabinNoiseGenerator()
        val samples = FloatArray(96_000) { cabin.nextSample() }

        assertArrayEquals(samples, FloatArray(samples.size) { twin.nextSample() }, 0f)
        assertTrue(samples.all { it.isFinite() && it in -1f..1f })
        // Leave headroom without reducing the preset to an inaudible bass signal.
        val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size)
        assertTrue("Unexpected cabin RMS: $rms", rms in 0.12..0.42)
    }

    @Test
    fun `cabin favors low rumble over hiss and retains some ventilation`() {
        for (rate in listOf(44_100, 48_000)) {
            val cabin = CabinNoiseGenerator(rate)
            val white = WhiteNoiseGenerator()
            repeat(rate / 10) { cabin.nextSample(); white.nextSample() }
            val cabinPcm = FloatArray(rate) { cabin.nextSample() }
            val whitePcm = FloatArray(rate) { white.nextSample() }
            val low = 65..215 step 5
            val air = 355..705 step 5
            val high = 2010..4010 step 25
            val lowPower = bandPower(cabinPcm, rate, low)
            val airflowPower = bandPower(cabinPcm, rate, air)
            val highPower = bandPower(cabinPcm, rate, high)

            assertTrue("Rumble did not dominate ventilation at $rate Hz", lowPower > airflowPower * 3)
            assertTrue("Ventilation collapsed into sub-bass at $rate Hz", airflowPower > highPower * 4)
            assertTrue("Too much hiss at $rate Hz", highPower < bandPower(whitePcm, rate, high) * 0.035)
        }
    }

    @Test
    fun `untouched airplane preset upgrades while edits and copies are retained`() {
        val oldMix = NoiseMix(NoiseType.WHITE, 0.35f)
        val library = SceneLibrary().select("builtin:airplane-cabin")
        val editedMix = oldMix.copy(noiseVolume = 0.7f)
        val current = checkNotNull(library.selected).mix

        assertEquals(NoiseType.CABIN, current.noiseType)
        assertEquals(current, library.restoreMix(oldMix))
        assertEquals(current, MixPreferences.decode(MixPreferences.encode(current)))
        assertEquals(editedMix, library.restoreMix(editedMix))
        assertEquals(oldMix, SceneLibrary().restoreMix(oldMix))
        val copy = library.save("user:copy", "My airplane", oldMix, checkNotNull(library.selected).purpose)
        assertEquals(oldMix, copy.restoreMix(oldMix))
    }

    /** Mean energy of evenly spaced Goertzel bins, not a claim about a single pitch. */
    private fun bandPower(samples: FloatArray, rate: Int, frequencies: IntProgression): Double =
        frequencies.map { frequency ->
            val coefficient = 2 * cos(2 * PI * frequency / rate)
            var one = 0.0
            var two = 0.0
            for (sample in samples) {
                val next = sample + coefficient * one - two
                two = one
                one = next
            }
            one * one + two * two - coefficient * one * two
        }.average()
}