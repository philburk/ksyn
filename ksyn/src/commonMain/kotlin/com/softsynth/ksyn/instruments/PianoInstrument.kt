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
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument

/**
 * Piano with several [PianoVoice]s that share a bridge.
 *
 * Strings that are not damped will ring in sympathy with the other notes.
 * To hear it, hold a low note and play short notes an octave or more above it.
 * It also works if the low note was played too softly to hear.
 *
 * Only the notes that have been played can resonate. The other strings of a real piano would
 * also resonate when the pedal is down, but that would use much more CPU time.
 */
class PianoInstrument private constructor(
    synth: Synthesizer,
    pianoVoices: Array<PianoVoice>,
    bridge: PianoBridge,
) : PolyphonicInstrument(
    synth = synth,
    voices = Array<PitchedVoice>(pianoVoices.size) { pianoVoices[it] },
    sharedProcessor = bridge,
) {
    /** @param numVoices should be more than the number of keys held, because notes ring when the pedal is down */
    constructor(synth: Synthesizer, numVoices: Int = DEFAULT_NUM_VOICES) :
            this(synth, Array(numVoices) { PianoVoice() }, PianoBridge())

    /** Strength of the sympathetic resonance, from 0.0 to 1.0. */
    val resonance: UnitInputPort = bridge.resonance

    /** The dampers are lifted when this is above 0.5. */
    val sustainPedal: UnitInputPort = getPortByName("SustainPedal") as UnitInputPort

    init {
        for (voice in pianoVoices) voice.connectBridge(bridge)
        usePreset(0)
    }

    companion object {
        const val DEFAULT_NUM_VOICES = 16
    }
}
