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

/**
 * Description of the modes of a vibrating object, such as a drum head or a wooden bar.
 *
 * The frequencies are relative to the frequency of the note, so the object can be tuned.
 * This uses arrays so that it can be changed when a note starts without allocating memory.
 * Call [notifyChanged] after changing it.
 *
 * @param maxModes most modes that it can hold
 */
class ModeSet(val maxModes: Int) {
    /** Number of modes in use. */
    var size = 0

    /** Frequency relative to the frequency of the note. */
    val ratios = DoubleArray(maxModes)

    /** Time in seconds to decay by 60 dB. */
    val decays = DoubleArray(maxModes)

    /** How much each mode is moved by a strike. Depends on where the object is struck. */
    val inputGains = DoubleArray(maxModes)

    /** How loud each mode is when it moves. */
    val outputGains = DoubleArray(maxModes)

    /** This is different after every change. */
    var version = 0
        private set

    fun set(index: Int, ratio: Double, decay: Double, inputGain: Double, outputGain: Double) {
        ratios[index] = ratio
        decays[index] = decay
        inputGains[index] = inputGain
        outputGains[index] = outputGain
    }

    fun notifyChanged() {
        version++
    }
}
