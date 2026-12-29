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

package com.softsynth.ksyn.instruments

import com.softsynth.ksyn.voices.InstrumentLibrary
import com.softsynth.ksyn.voices.VoiceDescription

/**
 * Stock instruments provided with the KSyn distribution.
 *
 * Like General MIDI, this separates the melodic instruments, which play tunes, from the rhythm
 * instruments, such as a kick drum. The two lists do not overlap.
 *
 * @author Phil Burk (C) 2011 Mobileer Inc
 */
object KSynInstrumentLibrary : InstrumentLibrary {
    private val descriptions = arrayOf(
        BowedStringVoice.getVoiceDescription(),
        DualOscillatorSynthVoice.getVoiceDescription(),
        MinimalSawVoice.getVoiceDescription(),
        PanningSaw.getVoiceDescription(),
        PianoVoice.getVoiceDescription(),
        ReedVoice.getVoiceDescription(),
        SubtractiveSynthVoice.getVoiceDescription(),
        WaveShapingVoice.getVoiceDescription(),
    )

    private val rhythmDescriptions = arrayOf(
        DrumVoice.getVoiceDescription(),
        DrumWoodFM.getVoiceDescription(),
        NoiseHit.getVoiceDescription(),
    )

    /** Melodic instruments. */
    override val voiceDescriptions: Array<VoiceDescription>
        get() = descriptions

    /** Rhythm instruments. Each preset is a different drum. */
    val rhythmVoiceDescriptions: Array<VoiceDescription>
        get() = rhythmDescriptions

    override val name: String
        get() = "KSynInstruments"
}
