/*
 * Copyright 2026 Phil Burk
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.softsynth.ksyn.instruments

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.dsp.DelayedModulator
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.ksyn.util.PseudoRandom
import kotlin.math.max
import kotlin.math.min

/**
 * Lips, tongue and throat of the player of a [ReedVoice].
 *
 * This combines the vibrato, flutter tongue, growl, tongue noise and loudness.
 * It could be built from about ten simple units, but this uses much less CPU time.
 *
 * The properties must only be changed in a synthesizer command.
 */
internal class ReedPlayerControl : UnitGenerator() {
    /** Envelope for the [tongueNoise]. */
    val tongue = UnitInputPort("Tongue")
    val amplitude = UnitInputPort("Amplitude", 0.5)

    /** In semitones. */
    val vibratoDepth = UnitInputPort("VibratoDepth")
    val vibratoRate = UnitInputPort("VibratoRate", 5.0)

    /** Offset in semitones for the vibrato. */
    val pitchOffset = UnitOutputPort("PitchOffset")

    /** Peak level for the breath envelope. */
    val pressureLevel = UnitOutputPort("PressureLevel")

    /** Peak level for the loudness envelope. */
    val loudnessLevel = UnitOutputPort("LoudnessLevel")

    /** Noise when the tongue lets go of the reed. */
    val tongueNoise = UnitOutputPort("TongueNoise")

    /** Pressure of the breath for the current note. */
    var pressure = 0.0f

    /** Loudness of the [tongueNoise]. */
    var tongueLevel = 0.0f

    // The breath that gets past the tongue.
    private var tongueGain = 1.0f
    private var isTongueClosing = false
    private var reopenSeconds = 0.02

    private var isVibrato = true
    private var flutterRate = 0.0
    private var flutterDepth = 0.0

    private val modulator = DelayedModulator()
    private var modulation = 0.0f
    private var smoothLoudness = 0.0f
    internal val random = PseudoRandom() // internal so that tests can set the seed

    init {
        addPort(tongue)
        addPort(amplitude)
        addPort(vibratoDepth)
        addPort(vibratoRate)
        addPort(pitchOffset)
        addPort(pressureLevel)
        addPort(loudnessLevel)
        addPort(tongueNoise)
    }

    /**
     * Stop the reed with the tongue so that a new note can start.
     * @param reopenSeconds time for the breath to return. If this is too fast then the reed may jump up an octave.
     */
    fun stopReed(reopenSeconds: Double) {
        isTongueClosing = true
        this.reopenSeconds = reopenSeconds
    }

    /** Players start a note without vibrato and then add it. */
    fun startVibrato() {
        isVibrato = true
        modulator.start(DelayedModulator.VIBRATO_DELAY, DelayedModulator.VIBRATO_FADE)
    }

    /**
     * Rapidly modulate the breath, for a flutter tongue or a growl.
     * @param rate in Hz
     * @param depth fraction of the breath
     */
    fun startFlutter(rate: Double, depth: Double) {
        isVibrato = false
        flutterRate = rate
        flutterDepth = depth
        modulator.start(0.0, FLUTTER_FADE)
    }

    fun stopModulation() {
        modulator.stop()
    }

    override fun generate() {
        val tongues = tongue.getValues()
        val pitchOffsets = pitchOffset.getValues()
        val pressures = pressureLevel.getValues()
        val loudnesses = loudnessLevel.getValues()
        val noises = tongueNoise.getValues()

        // Calculate the modulation once per block and interpolate.
        val target = nextModulation()
        val slope = (target - modulation) * (1.0f / Synthesizer.FRAMES_PER_BLOCK)
        val pitchScale = if (isVibrato) 1.0f else 0.0f
        val breathScale = if (isVibrato) VIBRATO_BREATH_DEPTH else 1.0f
        if (tongueGain <= 0.0f) isTongueClosing = false
        val tongueStep = if (isTongueClosing) {
            -(framePeriod / TONGUE_CLOSE_SECONDS).toFloat()
        } else {
            (framePeriod / reopenSeconds).toFloat()
        }

        val loudness = amplitude.getValues()[0]
        val smoothing = min(1.0, framePeriod / LOUDNESS_SECONDS).toFloat()

        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            modulation += slope
            val breathGain = 1.0f + (modulation * breathScale)
            pitchOffsets[i] = modulation * pitchScale
            tongueGain = min(max(tongueGain + tongueStep, 0.0f), 1.0f)
            pressures[i] = pressure * breathGain * tongueGain
            // Smooth the loudness so that slurs between soft and loud notes do not click.
            smoothLoudness += smoothing * (loudness - smoothLoudness)
            loudnesses[i] = smoothLoudness * breathGain
            noises[i] = random.nextRandomSample() * tongueLevel * tongues[i]
        }
        modulation = target
    }

    private fun nextModulation(): Float {
        val rate = if (isVibrato) vibratoRate.getValues()[0].toDouble() else flutterRate
        val depth = if (isVibrato) vibratoDepth.getValues()[0].toDouble() else flutterDepth
        return modulator.next(framePeriod * Synthesizer.FRAMES_PER_BLOCK, rate, depth)
    }

    companion object {
        private const val TONGUE_CLOSE_SECONDS = 0.004
        private const val FLUTTER_FADE = 0.03
        private const val LOUDNESS_SECONDS = 0.002

        /** Fraction of the breath to modulate for each semitone of vibrato. */
        private const val VIBRATO_BREATH_DEPTH = 0.4f
    }
}
