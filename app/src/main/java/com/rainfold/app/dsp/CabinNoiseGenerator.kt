package com.rainfold.app.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/** Continuous synthesized cabin bed: low engine rumble and a quieter layer of ventilation. */
class CabinNoiseGenerator(sampleRate: Int = 48_000) : NoiseGenerator {
    private val engineNoise = WhiteNoiseGenerator()
    private val airflowNoise = WhiteNoiseGenerator(0x3C6EF372FE94F82BL)
    private val subBass = LowPass(28, sampleRate)
    private val body = LowPass(190, sampleRate)
    private val smoothBody = LowPass(190, sampleRate)
    private val air = LowPass(720, sampleRate)
    private val lowAir = LowPass(240, sampleRate)

    override fun nextSample(): Float {
        // Remove sub-bass, then shape the rumble twice to avoid a bright broadband tail.
        val engine = engineNoise.nextSample()
        val rumble = smoothBody.process(body.process(engine - subBass.process(engine)))
        val flow = airflowNoise.nextSample()
        val ventilation = air.process(flow) - lowAir.process(flow)
        // No periodic tone or sample loop. Reserve headroom without hard-clipping transients.
        val sample = rumble * 5.6f + ventilation * 0.65f
        return sample / sqrt(1f + sample * sample)
    }

    private class LowPass(cutoffHz: Int, sampleRate: Int) {
        init { require(sampleRate > 0) }

        private val coefficient = (1.0 - exp(-2.0 * PI * cutoffHz / sampleRate)).toFloat()
        private var value = 0f

        fun process(input: Float): Float {
            value += coefficient * (input - value)
            return value
        }
    }
}