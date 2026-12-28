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
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.Circuit
import com.softsynth.ksyn.unitgen.ModalBody
import com.softsynth.ksyn.unitgen.Multiply
import com.softsynth.ksyn.unitgen.PassThrough
import com.softsynth.ksyn.unitgen.UnitSink
import com.softsynth.ksyn.unitgen.UnitSource
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.OnOffAllocator
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.StringZoneAllocator

/**
 * Wraps a shared [ModalBody] with bridge-mute scalers for [Articulation.MUTE] (*con sordino*).
 */
internal class MutedModalBody(
    val modalBody: ModalBody = ModalBody(),
) : Circuit(), UnitSink, UnitSource {

    private val resonanceControl = PassThrough()
    private val resonanceMuteScaler = Multiply()
    private val bodyMixControl = PassThrough()
    private val bodyMixMuteScaler = Multiply()

    override val input: UnitInputPort = modalBody.input
    val bodySize: UnitInputPort = modalBody.bodySize
    val resonance: UnitInputPort = resonanceControl.input
    val bodyMix: UnitInputPort = bodyMixControl.input
    val output: UnitOutputPort = modalBody.output

    init {
        add(resonanceControl)
        add(resonanceMuteScaler)
        add(bodyMixControl)
        add(bodyMixMuteScaler)
        add(modalBody)

        resonanceControl.output.connect(resonanceMuteScaler.inputA)
        resonanceMuteScaler.inputB.set(1.0)
        resonanceMuteScaler.output.connect(modalBody.resonance)

        bodyMixControl.output.connect(bodyMixMuteScaler.inputA)
        bodyMixMuteScaler.inputB.set(1.0)
        bodyMixMuteScaler.output.connect(modalBody.bodyMix)

        resonance.setup(modalBody.resonance)
        bodyMix.setup(modalBody.bodyMix)

        addPort(input, "Input")
        addPort(bodySize, "BodySize")
        addPort(resonance, "Resonance")
        addPort(bodyMix, "BodyMix")
        addPort(output, "Output")
    }

    fun setMuted(isMuted: Boolean, timeStamp: TimeStamp) {
        resonanceMuteScaler.inputB.set(
            if (isMuted) BowedStringVoice.MUTE_RESONANCE_SCALE else 1.0,
            timeStamp,
        )
        bodyMixMuteScaler.inputB.set(
            if (isMuted) BowedStringVoice.MUTE_BODY_MIX_SCALE else 1.0,
            timeStamp,
        )
    }

    override fun getOutputPort(): UnitOutputPort = output
}

/**
 * Polyphonic bowed string instrument combining multiple [BowedStringVoice] strings
 * with a single shared [ModalBody] acoustic resonator.
 *
 * By default ([useStringPitchZones] = false), notes are allocated across strings using
 * standard [OnOffAllocator] voice allocation. Setting [useStringPitchZones] = true switches
 * to [StringZoneAllocator], assigning notes to strings by open-string pitch zones
 * (e.g., G3, D4, A4, E5 for Violin) with monophonic takeover per string.
 */
class BowedStringInstrument private constructor(
    synth: Synthesizer,
    val stringVoices: Array<BowedStringVoice>,
    private val mutedBody: MutedModalBody,
    useStringPitchZones: Boolean,
) : PolyphonicInstrument(
    synth = synth,
    voices = Array<PitchedVoice>(stringVoices.size) { stringVoices[it] },
    sharedProcessor = mutedBody,
    voiceAllocator = if (useStringPitchZones) {
        StringZoneAllocator(
            Array<PitchedVoice>(stringVoices.size) { stringVoices[it] },
            BowedStringVoice.VIOLIN_OPEN_STRINGS,
        )
    } else {
        OnOffAllocator(Array<PitchedVoice>(stringVoices.size) { stringVoices[it] })
    },
) {
    constructor(
        synth: Synthesizer,
        numStrings: Int = DEFAULT_NUM_STRINGS,
        useStringPitchZones: Boolean = false,
        modalBody: ModalBody = ModalBody(),
    ) : this(
        synth = synth,
        stringVoices = Array(numStrings) { BowedStringVoice() },
        mutedBody = MutedModalBody(modalBody),
        useStringPitchZones = useStringPitchZones,
    )

    /** The single shared [ModalBody] resonator for all strings of this instrument. */
    val modalBody: ModalBody = mutedBody.modalBody

    val bodySize: UnitInputPort = mutedBody.bodySize
    val resonance: UnitInputPort = mutedBody.resonance
    val bodyMix: UnitInputPort = mutedBody.bodyMix

    val bowPosition: UnitInputPort = getPortByName("BowPosition") as UnitInputPort
    val decay: UnitInputPort = getPortByName("Decay") as UnitInputPort
    val brightness: UnitInputPort = getPortByName("Brightness") as UnitInputPort

    /** Depth of the vibrato in semitones, above and below the pitch of the note. */
    val vibratoDepth: UnitInputPort = getPortByName("VibratoDepth") as UnitInputPort

    /** Average rate of the vibrato in Hz. Each note is slightly faster or slower. */
    val vibratoRate: UnitInputPort = getPortByName("VibratoRate") as UnitInputPort

    private var activePresetIndex: Int = 0

    var useStringPitchZones: Boolean = useStringPitchZones
        set(value) {
            if (field != value) {
                field = value
                val preset = BowedStringVoice.PRESETS[activePresetIndex % BowedStringVoice.PRESETS.size]
                voiceAllocator = if (value) {
                    StringZoneAllocator(voices, preset.openStringPitches)
                } else {
                    OnOffAllocator(voices)
                }
            }
        }

    init {
        usePreset(0)
    }

    override fun usePreset(presetIndex: Int) {
        activePresetIndex = presetIndex
        super.usePreset(presetIndex)
        val preset = BowedStringVoice.PRESETS[presetIndex % BowedStringVoice.PRESETS.size]
        bodySize.set(preset.bodySize)
        resonance.set(preset.resonance)
        bodyMix.set(preset.bodyMix)
        (voiceAllocator as? StringZoneAllocator<PitchedVoice>)?.openStringPitches = preset.openStringPitches
    }

    override fun noteOn(
        tag: Int,
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp?,
        articulation: Articulation,
    ) {
        val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
        synth.queueCommand {
            mutedBody.setMuted(articulation == Articulation.MUTE, ts)
        }
        super.noteOn(tag, pitch, amplitude, timeStamp, articulation)
    }

    override fun noteOn(tag: Int, pitch: Double, amplitude: Double, timeStamp: TimeStamp?) {
        noteOn(tag, pitch, amplitude, timeStamp, Articulation.NORMAL)
    }

    /**
     * Configure custom open-string pitches (in MIDI semitones, ascending) and enable
     * pitch-zone string allocation.
     */
    fun setStringTuning(openStringPitches: DoubleArray) {
        val zoneAllocator = voiceAllocator as? StringZoneAllocator<PitchedVoice>
        if (zoneAllocator != null) {
            zoneAllocator.openStringPitches = openStringPitches
        } else {
            useStringPitchZones = true
            (voiceAllocator as? StringZoneAllocator<PitchedVoice>)?.openStringPitches = openStringPitches
        }
    }

    companion object {
        const val DEFAULT_NUM_STRINGS = 4
    }
}
