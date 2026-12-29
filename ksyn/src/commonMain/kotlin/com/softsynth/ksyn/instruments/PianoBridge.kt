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
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.StiffStringResonator
import com.softsynth.ksyn.unitgen.UnitFilter
import com.softsynth.ksyn.unitgen.UnitGenerator
import kotlin.math.max

/**
 * The bridge that is shared by all the strings of a piano.
 *
 * The sound of the voices passes through this unchanged. It also adds up the motion of the strings,
 * so that every undamped string can be shaken by the others. This is called sympathetic resonance.
 *
 * Each string hears the previous block. That short delay does not matter because the effect is slow.
 *
 * The feedback cannot blow up. The gain from the bridge, through a voice, and back to the bridge is never more
 * than [resonance] * [MAX_COUPLING] / (number of other undamped voices).
 * So the sum for all of the paths into any voice is always less than 1.0.
 */
internal class PianoBridge : UnitFilter() {
    /** Strength of the sympathetic resonance, from 0.0 to 1.0. */
    val resonance = UnitInputPort("Resonance", DEFAULT_RESONANCE)

    /** Total motion of the strings during the previous block. */
    val motion = FloatArray(Synthesizer.FRAMES_PER_BLOCK)

    /** Gain for each voice, before allowing for the losses in its strings. */
    var coupling = 0.0f
        private set

    private val strings = ArrayList<PianoStringCoupling>()

    init {
        addPort(resonance)
        resonance.setup(0.0, DEFAULT_RESONANCE, 1.0)
    }

    fun addStrings(coupling: PianoStringCoupling) {
        strings.add(coupling)
    }

    override fun generate() {
        input.getValues().copyInto(output.getValues())

        var numUndamped = 0
        for (i in strings.indices) {
            if (strings[i].isUndamped) numUndamped++
        }
        val amount = resonance.getValues()[0].coerceIn(0.0f, 1.0f)
        if (numUndamped == 0 || amount == 0.0f) {
            coupling = 0.0f
            return
        }
        motion.fill(0.0f)
        var numMoving = 0
        for (i in strings.indices) {
            if (strings[i].isEnabled) {
                strings[i].addMotionTo(motion)
                numMoving++
            }
        }
        // A string is not shaken by itself.
        coupling = if (numMoving < 2) 0.0f else amount * MAX_COUPLING / max(1, numUndamped - 1)
    }

    companion object {
        const val DEFAULT_RESONANCE = 0.7

        /** Must be less than 1.0 for stability. */
        const val MAX_COUPLING = 0.8f
    }
}

/**
 * Drives the two waveguides of one voice with the motion of the strings of the other voices.
 */
internal class PianoStringCoupling(
    private val bridge: PianoBridge,
    private val control: PianoPlayerControl,
    private val string1: StiffStringResonator,
    private val string2: StiffStringResonator,
) : UnitGenerator() {
    val output1 = UnitOutputPort("Output1")
    val output2 = UnitOutputPort("Output2")

    /** Level of the first waveguide. The level of the other one is 1.0 minus this. */
    var firstLevel = 0.5f

    /** What this voice added to the bridge. */
    private val ownMotion = FloatArray(Synthesizer.FRAMES_PER_BLOCK)

    val isUndamped: Boolean
        get() = isEnabled && !control.isDamped

    init {
        addPort(output1)
        addPort(output2)
    }

    override fun generate() {
        val outputs1 = output1.getValues()
        val outputs2 = output2.getValues()
        val coupling = bridge.coupling
        if (coupling == 0.0f || control.isDamped) {
            outputs1.fill(0.0f)
            outputs2.fill(0.0f)
            return
        }
        // A string can amplify its input by 1 / (1 - loopGain), so this limits the gain to the coupling.
        val gain1 = coupling * (1.0f - string1.loopGain)
        val gain2 = coupling * (1.0f - string2.loopGain)
        for (i in ownMotion.indices) {
            val others = bridge.motion[i] - ownMotion[i]
            outputs1[i] = gain1 * others
            outputs2[i] = gain2 * others
        }
    }

    /** Called by the bridge after the strings have been generated. */
    fun addMotionTo(sum: FloatArray) {
        val values1 = string1.output.getValues()
        val values2 = string2.output.getValues()
        val secondLevel = 1.0f - firstLevel
        for (i in ownMotion.indices) {
            val motion = (firstLevel * values1[i]) + (secondLevel * values2[i])
            ownMotion[i] = motion
            sum[i] += motion
        }
    }

    fun clear() {
        ownMotion.fill(0.0f)
    }
}
