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

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.dsp.ModeBank
import com.softsynth.ksyn.dsp.ModeSet
import com.softsynth.ksyn.ports.UnitInputPort
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Something that rings when it is struck, such as a drum head or a wooden bar.
 *
 * Send a short pulse to the [input] to strike it. Each of the [modes] is a decaying sine wave.
 *
 * A drum head is stretched when it moves a long way, which raises the pitch until the motion dies away.
 * The extra tension is proportional to the energy of the head. This idea is from
 * "Energy Based Synthesis of Tension Modulation in Membranes" by Marogna, Avanzini and Bank.
 *
 * @param modes can be changed at any time, even while it is ringing
 */
class ModalResonator(val modes: ModeSet) : UnitFilter(), SupportsAutoDisable {
    /** Frequency in Hz of a mode with a ratio of 1.0 */
    val frequency = UnitInputPort("Frequency", 220.0)

    /** Scales the decay time of all the modes. */
    val decay = UnitInputPort("Decay", 1.0)

    /** Makes high modes decay faster. Zero uses the natural decay times. */
    val damping = UnitInputPort("Damping", 0.0)

    /** How far the pitch rises, in semitones, when the energy is 1.0 */
    val glide = UnitInputPort("Glide", 0.0)

    private val bank = ModeBank(modes.maxModes)

    // Parameters for the current block. Recalculate only when they change.
    private var blockVersion = -1
    private var blockFrequency = -1.0f
    private var blockDecay = -1.0f
    private var blockDamping = -1.0f
    private var blockGlide = 0.0f
    private var tensionScale = 0.0

    private var autoDisableTarget: UnitGenerator? = null
    private var autoDisableEnabled = false
    private var quietFrames = 0

    override val isAutoDisableEnabled: Boolean
        get() = autoDisableEnabled

    /** The unit is disabled when the sound stays below this level. Default is -90 dB. */
    var autoDisableThreshold = 3.0e-5f

    /** Minimum time in seconds that it must be quiet before it is disabled. */
    var autoDisableQuietTime = 0.03

    init {
        for (port in listOf(frequency, decay, damping, glide)) addPort(port)
        frequency.setup(20.0, 220.0, 5000.0)
        decay.setup(0.05, 1.0, 4.0)
        damping.setup(0.0, 0.0, 2.0)
        glide.setup(0.0, 0.0, 6.0)
    }

    override fun generate() {
        val outputs = output.getValues()
        val inputs = input.getValues()
        updateModes()
        updateGlide()
        bank.process(inputs, outputs)

        if (autoDisableEnabled) {
            var peak = 0.0f
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                peak = max(peak, max(abs(inputs[i]), abs(outputs[i])))
            }
            checkAutoDisable(peak)
        }
    }

    private fun updateModes() {
        val currentFrequency = frequency.getValues()[0]
        val currentDecay = decay.getValues()[0]
        val currentDamping = damping.getValues()[0]
        if (modes.version == blockVersion && currentFrequency == blockFrequency &&
            currentDecay == blockDecay && currentDamping == blockDamping
        ) return
        blockVersion = modes.version
        blockFrequency = currentFrequency
        blockDecay = currentDecay
        blockDamping = currentDamping
        bank.setup(modes, currentFrequency.toDouble(), currentDecay.toDouble(), currentDamping.toDouble(), frameRate)
    }

    private fun updateGlide() {
        val currentGlide = glide.getValues()[0]
        if (currentGlide != blockGlide) {
            blockGlide = currentGlide
            // The frequency is proportional to the square root of the tension.
            tensionScale = max(0.0, 2.0.pow(currentGlide / 6.0) - 1.0)
        }
        // The limit prevents a loud roll from raising the pitch too far.
        val energy = min(MAX_ENERGY, bank.energy.toDouble())
        bank.setPitchRatio(sqrt(1.0 + (tensionScale * energy)))
    }

    private fun checkAutoDisable(peak: Float) {
        if (peak < autoDisableThreshold) {
            quietFrames += Synthesizer.FRAMES_PER_BLOCK
            if (quietFrames >= autoDisableQuietTime * frameRate) {
                clear()
                // A disabled unit holds its last value, so make it zero.
                output.getValues().fill(0.0f)
                (autoDisableTarget ?: this).disableAtEndOfBlock()
            }
        } else {
            quietFrames = 0
        }
    }

    /**
     * Disable the unit when it becomes quiet. This can be used to reduce CPU load.
     * The unit starts off disabled. Whatever strikes it must enable it again, for example in noteOn().
     *
     * @param unit the unit to disable, for example a Circuit containing this unit. Defaults to this unit.
     */
    override fun setupAutoDisable(unit: UnitGenerator) {
        autoDisableTarget = unit
        autoDisableEnabled = true
        quietFrames = 0
        unit.isEnabled = false
    }

    override fun setAutoDisableEnabled(enabled: Boolean) {
        val wasEnabled = autoDisableEnabled
        quietFrames = 0
        autoDisableEnabled = enabled
        if (wasEnabled && !enabled) {
            // Nothing would enable it again, so let it run.
            (autoDisableTarget ?: this).isEnabled = true
        }
    }

    /** Silence all of the modes. */
    fun clear() {
        bank.clear()
        quietFrames = 0
    }

    companion object {
        private const val MAX_ENERGY = 1.5
    }
}
