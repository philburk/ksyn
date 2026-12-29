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

package com.softsynth.ksyn.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Bank of decaying sine waves for modal synthesis.
 *
 * Each mode is a point that rotates around the origin and gets closer to it on every frame.
 * The input pushes the point sideways and the output is its height:
 *
 * <pre>
 * x' = (c * x) - (s * y) + (inputGain * input)
 * y' = (s * x) + (c * y)
 * output = sum of (outputGain * y')
 * </pre>
 *
 * Unlike a normal two-pole filter, this is accurate at low frequencies when using floats,
 * and the frequency can change without changing the level. It is always stable.
 *
 * Modes that have become silent are skipped, so this uses less CPU time as the sound decays.
 *
 * @param maxModes most modes that can be used
 */
class ModeBank(val maxModes: Int) {
    private val omegas = DoubleArray(maxModes)

    // Rotation and decay for one frame, at the pitch ratio of 1.0 and at the current ratio.
    private val baseCosines = FloatArray(maxModes)
    private val baseSines = FloatArray(maxModes)
    private val cosines = FloatArray(maxModes)
    private val sines = FloatArray(maxModes)

    private val inputGains = FloatArray(maxModes)
    private val outputGains = FloatArray(maxModes)
    private val xs = FloatArray(maxModes)
    private val ys = FloatArray(maxModes)
    private var pitchRatio = 1.0

    /** Number of modes in use. */
    var size = 0
        private set

    /** Energy of all the modes at the end of the previous block. */
    var energy = 0.0f
        private set

    /**
     * Change all of the modes. Any sound that is ringing will continue.
     *
     * @param frequency in Hz, for a mode with a ratio of 1.0
     * @param decayScale multiplied by the decay time of every mode
     * @param damping makes the high modes decay faster. The decay time is divided by ratio^damping.
     */
    fun setup(modes: ModeSet, frequency: Double, decayScale: Double, damping: Double, frameRate: Double) {
        for (i in modes.size until size) {
            xs[i] = 0.0f
            ys[i] = 0.0f
        }
        size = modes.size
        pitchRatio = 1.0
        for (i in 0 until size) {
            val modeFrequency = frequency * modes.ratios[i]
            // A mode that is too high would alias, so silence it.
            val isAudible = modeFrequency < (MAX_FREQUENCY_RATIO * frameRate)
            val omega = if (isAudible) 2.0 * PI * modeFrequency / frameRate else 0.0
            val seconds = decayScale * modes.decays[i] * modes.ratios[i].pow(-damping)
            val radius = if (isAudible && seconds > 0.0) 10.0.pow(-3.0 / (seconds * frameRate)) else 0.0
            omegas[i] = omega
            baseCosines[i] = (radius * cos(omega)).toFloat()
            baseSines[i] = (radius * sin(omega)).toFloat()
            cosines[i] = baseCosines[i]
            sines[i] = baseSines[i]
            inputGains[i] = if (isAudible) modes.inputGains[i].toFloat() else 0.0f
            outputGains[i] = modes.outputGains[i].toFloat()
        }
    }

    /**
     * Bend the pitch of all the modes together.
     * This is fast enough to call for every block, but should not be used for more than a few semitones.
     */
    fun setPitchRatio(ratio: Double) {
        if (abs(ratio - pitchRatio) < MIN_RATIO_CHANGE) return
        pitchRatio = ratio
        for (i in 0 until size) {
            // Rotate by a small extra angle. These approximations never increase the length.
            val angle = (omegas[i] * (ratio - 1.0)).toFloat()
            val square = angle * angle
            val c = 1.0f - (0.5f * square)
            val s = angle * (1.0f - (square * (1.0f / 6.0f)))
            cosines[i] = (baseCosines[i] * c) - (baseSines[i] * s)
            sines[i] = (baseSines[i] * c) + (baseCosines[i] * s)
        }
    }

    /** Process one block. The arrays must be the same size. */
    fun process(input: FloatArray, output: FloatArray) {
        output.fill(0.0f)
        var isInputSilent = true
        for (v in input) {
            if (v != 0.0f) isInputSilent = false
        }
        var sum = 0.0f
        for (m in 0 until size) {
            var x = xs[m]
            var y = ys[m]
            if (isInputSilent && x == 0.0f && y == 0.0f) continue
            val c = cosines[m]
            val s = sines[m]
            val outputGain = outputGains[m]
            if (isInputSilent) {
                for (i in output.indices) {
                    val next = (c * x) - (s * y)
                    y = (s * x) + (c * y)
                    x = next
                    output[i] += outputGain * y
                }
            } else {
                val inputGain = inputGains[m]
                for (i in output.indices) {
                    val next = (c * x) - (s * y) + (inputGain * input[i])
                    y = (s * x) + (c * y)
                    x = next
                    output[i] += outputGain * y
                }
            }
            val level = (x * x) + (y * y)
            if (isInputSilent && level < SILENT_ENERGY) {
                x = 0.0f
                y = 0.0f
            }
            sum += level
            xs[m] = x
            ys[m] = y
        }
        energy = sum
    }

    /** Silence all of the modes. */
    fun clear() {
        xs.fill(0.0f)
        ys.fill(0.0f)
        energy = 0.0f
    }

    companion object {
        private const val MAX_FREQUENCY_RATIO = 0.45

        /** About a third of a cent. */
        private const val MIN_RATIO_CHANGE = 0.0002

        /** This is -120 dB. */
        private const val SILENT_ENERGY = 1.0e-12f
    }
}
