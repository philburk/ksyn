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

package com.softsynth.ksyn.unitgen

import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort

/**
 * Acoustic body resonator built as a [Circuit] of parallel [FilterBandPass] modes.
 *
 * Each mode models one prominent air or wood resonance of a string instrument body
 * (by default: Helmholtz air mode A0, main wood modes B1-/B1+, and the bridge hill).
 * Scaling [bodySize] inversely shifts all modal frequencies and the upper roll-off,
 * morphing smoothly between violin (1.0), viola (~1.25), and cello (~2.5).
 *
 * Because the body sits in series after the string, it adds no feedback loop and is
 * always stable.
 *
 * @param modes resonant modes defined at [bodySize] = 1.0
 */
class ModalBody(
    modes: List<Mode> = DEFAULT_MODES,
) : Circuit(), UnitSink, UnitSource {

    /**
     * One acoustic resonance mode of the instrument body.
     *
     * @param frequency center frequency in Hz at [bodySize] = 1.0
     * @param q resonance sharpness (higher = narrower, more ringy)
     * @param gain signed amplitude weight in the modal mix
     */
    data class Mode(
        val frequency: Double,
        val q: Double,
        val gain: Double,
    )

    private val inputSplitter = PassThrough()
    private val bodySizeInput = PassThrough()
    private val resonanceInput = PassThrough()
    private val bodyMixInput = PassThrough()

    private val sizeScale = Divide()
    private val dryMixGain = Subtract()
    private val modeMixer = MixerMono(modes.size.coerceAtLeast(1))
    private val toneFreqMultiplier = Multiply()
    private val toneFilter = FilterLowPass()
    private val outputMixer = MixerMono(2)

    /** Audio signal from the string bridge. */
    override var input: UnitInputPort = inputSplitter.input

    /**
     * Relative size of the body (1.0 = violin, ~1.25 = viola, ~2.5 = cello).
     * Modal center frequencies scale inversely with this value.
     */
    val bodySize: UnitInputPort = bodySizeInput.input

    /** Scales the Q of all resonant modes (0.2 = damped, 1.0 = natural, 3.0 = ringy). */
    val resonance: UnitInputPort = resonanceInput.input

    /** Blend between raw bridge signal (0.0) and resonant body (1.0). */
    val bodyMix: UnitInputPort = bodyMixInput.input

    /** Combined dry + resonant body output. */
    val output: UnitOutputPort = outputMixer.output

    init {
        require(modes.isNotEmpty()) { "ModalBody requires at least one mode." }

        // Add control splitters and math units first so standalone generate() runs in topological order.
        add(inputSplitter)
        add(bodySizeInput)
        add(resonanceInput)
        add(bodyMixInput)

        sizeScale.inputA.set(1.0)
        bodySizeInput.output.connect(sizeScale.inputB)
        add(sizeScale)

        dryMixGain.inputA.set(1.0)
        bodyMixInput.output.connect(dryMixGain.inputB)
        add(dryMixGain)

        modes.forEachIndexed { index, mode ->
            val freqMult = Multiply()
            freqMult.inputA.set(mode.frequency)
            sizeScale.output.connect(freqMult.inputB)
            add(freqMult)

            val qMult = Multiply()
            qMult.inputA.set(mode.q)
            resonanceInput.output.connect(qMult.inputB)
            add(qMult)

            val bandPass = FilterBandPass()
            inputSplitter.output.connect(bandPass.input)
            freqMult.output.connect(bandPass.frequency)
            qMult.output.connect(bandPass.Q)
            bandPass.amplitude.set(mode.gain)
            add(bandPass)

            bandPass.output.connect(0, modeMixer.input, index)
        }

        modeMixer.amplitude.set(BODY_GAIN)
        add(modeMixer)

        toneFreqMultiplier.inputA.set(BASE_LOWPASS_FREQUENCY)
        sizeScale.output.connect(toneFreqMultiplier.inputB)
        add(toneFreqMultiplier)

        modeMixer.output.connect(toneFilter.input)
        toneFreqMultiplier.output.connect(toneFilter.frequency)
        toneFilter.Q.set(BUTTERWORTH_Q)
        add(toneFilter)

        // Part 0 = dry signal, Part 1 = filtered modal body.
        inputSplitter.output.connect(0, outputMixer.input, 0)
        dryMixGain.output.connect(0, outputMixer.gain, 0)
        toneFilter.output.connect(0, outputMixer.input, 1)
        bodyMixInput.output.connect(0, outputMixer.gain, 1)
        add(outputMixer)

        // Expose Circuit ports.
        addPort(input, "Input")
        addPort(bodySize, "BodySize")
        addPort(resonance, "Resonance")
        addPort(bodyMix, "BodyMix")
        addPort(output, "Output")

        bodySize.setup(0.4, 1.0, 4.0)
        resonance.setup(0.2, 1.0, 3.0)
        bodyMix.setup(0.0, 0.75, 1.0)
    }

    override fun getOutputPort(): UnitOutputPort = output

    companion object {
        private const val BASE_LOWPASS_FREQUENCY = 10500.0
        private const val BODY_GAIN = 2.8
        private const val BUTTERWORTH_Q = 0.70710678

        /**
         * Representative violin body resonances (at bodySize = 1.0):
         * A0 air cavity (~280 Hz), B1- / B1+ main wood modes (~460 Hz, ~540 Hz),
         * and the bridge hill (~2400 Hz).
         */
        val DEFAULT_MODES = listOf(
            Mode(frequency = 280.0, q = 8.0, gain = 0.85),
            Mode(frequency = 460.0, q = 10.0, gain = -0.80),
            Mode(frequency = 540.0, q = 10.0, gain = 0.90),
            Mode(frequency = 2400.0, q = 3.0, gain = 0.65),
        )
    }
}
