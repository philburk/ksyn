/*
 * Copyright 2011 Phil Burk, Mobileer Inc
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

package com.softsynth.ksyn.util

import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.voices.Articulation

/**
 * A note player that references one or more voices by a noteNumber. This is similar to the MIDI
 * protocol that references voices by an integer pitch or keyIndex.
 * 
 * @author Phil Burk (C) 2011 Mobileer Inc
 */
interface Instrument {
    // This will be applied to the voice when noteOn is called.
    fun usePreset(presetIndex: Int, timeStamp: TimeStamp? = null)

    fun noteOn(tag: Int, frequency: Double, amplitude: Double, timeStamp: TimeStamp? = null)

    /**
     * Trigger a note with an explicit [articulation].
     * Instruments that do not handle articulations ignore it by default.
     */
    fun noteOn(
        tag: Int,
        frequency: Double,
        amplitude: Double,
        timeStamp: TimeStamp?,
        articulation: Articulation,
    ) {
        noteOn(tag, frequency, amplitude, timeStamp)
    }

    fun noteOff(tag: Int, timeStamp: TimeStamp? = null)

    fun setPort(portName: String, value: Double, timeStamp: TimeStamp? = null) {}

    fun setPort(tag: Int, portName: String, value: Double, timeStamp: TimeStamp? = null)

    fun setPitchBend(value: Double, timeStamp: TimeStamp? = null) {}

    fun setPitchBend(tag: Int, value: Double, timeStamp: TimeStamp? = null) {}

    fun allNotesOff(timeStamp: TimeStamp? = null)
}
