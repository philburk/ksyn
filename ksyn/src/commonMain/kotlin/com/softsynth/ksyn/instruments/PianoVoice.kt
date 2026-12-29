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
import com.softsynth.ksyn.unitgen.LinearRamp
import com.softsynth.ksyn.unitgen.LongitudinalWaves
import com.softsynth.ksyn.unitgen.MixerMono
import com.softsynth.ksyn.unitgen.StiffStringResonator
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.VoiceDescription

/**
 * Physical model of one note of a piano.
 *
 * Every note uses two [StiffStringResonator]s that are slightly different.
 * A string vibrates up and down, and also from side to side. The vertical motion moves the bridge,
 * so it is loud but decays quickly. The horizontal motion is quieter and rings longer.
 * The two beat against each other, so every partial evolves in its own way.
 * Notes with several strings behave in a similar way.
 *
 * The strings are struck with the response of a soundboard, so no other body filter is needed.
 * This is called commuted synthesis.
 *
 * [Articulation.MUTE] plays with the soft pedal and [Articulation.MARCATO] is a harder strike.
 * The others are played as [Articulation.NORMAL].
 */
class PianoVoice : Circuit(), PitchedVoice {

    /**
     * @property decay scales the time that the strings ring
     * @property detune in cents for each string of a pair
     * @property stiffness scales the inharmonicity
     */
    internal class PianoPreset(
        val name: String,
        val hardness: Double,
        val brightness: Double,
        val knock: Double,
        val decay: Double,
        val detune: Double,
        val stiffness: Double,
    )

    private val control = PianoPlayerControl()
    private val string1 = StiffStringResonator(MIN_FREQUENCY, bridgePosition = 0.31)
    private val string2 = StiffStringResonator(MIN_FREQUENCY, bridgePosition = 0.43)
    private val stealRamp = LinearRamp()
    internal val longitudinal = LongitudinalWaves()
    private val mixer = MixerMono(4) // two strings, the knock and the longitudinal waves

    /** Pitch of the note in semitones, including any pitch bend. */
    val pitch: UnitInputPort = control.pitch

    /** Scales the strength of the strike. */
    val amplitude: UnitInputPort = control.amplitude

    /** Hardness of the hammer, from 0.0 to 1.0. */
    val hardness: UnitInputPort = control.hardness

    /** How long the high partials ring, from 0.0 to 1.0. */
    val brightness: UnitInputPort = control.brightness

    /** Level of the thump when the hammer hits, from 0.0 to 1.0. */
    val knock: UnitInputPort = control.knockLevel

    /** Scales the time that the strings ring. */
    val decay: UnitInputPort = control.decay

    /** How far a pair of strings is out of tune. In cents, up for one and down for the other. */
    val detune: UnitInputPort = control.detune

    /** Scales the stiffness of the strings. Zero gives exact harmonics, like a plucked nylon string. */
    val stiffness: UnitInputPort = control.stiffness

    /** The dampers are lifted when this is above 0.5. */
    val sustainPedal: UnitInputPort = control.sustainPedal

    /** Only used if the voice is part of a [PianoInstrument]. */
    private var coupling: PianoStringCoupling? = null

    // The state of the note is only used by commands that are run by the synthesizer at the time of the note.
    private var noteCount = 0
    private var currentPitch = Double.NaN
    private var isHeld = false

    init {
        for (unit in listOf(control, string1, string2, longitudinal, stealRamp, mixer)) add(unit)

        control.strike.connect(string1.input)
        control.strike.connect(string2.input)
        control.inharmonicity1.connect(string1.inharmonicity)
        control.inharmonicity2.connect(string2.inharmonicity)
        control.brightness1.connect(string1.brightness)
        control.brightness2.connect(string2.brightness)
        control.frequency1.connect(string1.frequency)
        control.frequency2.connect(string2.frequency)
        control.decay1.connect(string1.decay)
        control.decay2.connect(string2.decay)

        string1.output.connect(0, mixer.input, 0)
        string2.output.connect(0, mixer.input, 1)
        control.knock.connect(0, mixer.input, 2)
        // The connections to an input are added together.
        string1.output.connect(longitudinal.input)
        string2.output.connect(longitudinal.input)
        longitudinal.output.connect(0, mixer.input, 3)
        stealRamp.input.set(1.0)
        stealRamp.output.connect(mixer.amplitude)

        addPort(pitch, "Pitch")
        addPort(amplitude, "Amplitude")
        addPort(hardness, "Hardness")
        addPort(brightness, "Brightness")
        addPort(knock, "Knock")
        addPort(decay, "Decay")
        addPort(detune, "Detune")
        addPort(stiffness, "Stiffness")
        addPort(sustainPedal, "SustainPedal")

        pitch.setup(0.0, 60.0, 128.0)
        pitch.isValueAdded = true
        amplitude.setup(0.0, 1.0, 2.0)
        hardness.setup(0.0, 0.5, 1.0)
        brightness.setup(0.0, 0.5, 1.0)
        knock.setup(0.0, 0.5, 1.0)
        decay.setup(0.1, 1.0, 3.0)
        detune.setup(0.0, 1.0, 20.0)
        stiffness.setup(0.0, 1.0, 4.0)
        sustainPedal.setup(0.0, 0.0, 1.0)

        // The first string always rings longer than the second.
        string1.setupAutoDisable(this)

        usePreset(0)
    }

    /** Let the strings of other voices shake these strings. Call this before the voice is played. */
    internal fun connectBridge(bridge: PianoBridge) {
        val newCoupling = PianoStringCoupling(bridge, control, string1, string2)
        add(newCoupling)
        newCoupling.output1.connect(string1.input)
        newCoupling.output2.connect(string2.input)
        bridge.addStrings(newCoupling)
        coupling = newCoupling
    }

    override fun noteOn(pitch: Double, amplitude: Double, timeStamp: TimeStamp) {
        noteOn(pitch, amplitude, timeStamp, Articulation.NORMAL)
    }

    override fun noteOn(
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp,
        articulation: Articulation,
    ) {
        // Wait until the note starts because a voice that was enabled early would disable itself.
        runAt(timeStamp.time) { startNote(pitch, amplitude.coerceIn(0.0, 1.0), articulation, timeStamp.time) }
    }

    override fun noteOff(timeStamp: TimeStamp) {
        runAt(timeStamp.time) {
            isHeld = false
            control.isKeyDown = false
            updateAutoDisable()
        }
    }

    override fun setPitchBend(pitchBend: Double, timeStamp: TimeStamp) {
        runAt(timeStamp.time) { pitch.set(currentPitch + pitchBend) }
    }

    private fun startNote(newPitch: Double, amplitude: Double, articulation: Articulation, time: Double) {
        noteCount++
        isHeld = true
        val velocity = when (articulation) {
            Articulation.MUTE -> amplitude * 0.6
            Articulation.MARCATO -> (amplitude * 1.3).coerceAtMost(1.0)
            else -> amplitude
        }
        if (isEnabled && newPitch != currentPitch) {
            // Silence the old note because changing the length of a ringing string makes a chirp.
            stealRamp.time.set(STEAL_SECONDS)
            stealRamp.input.set(0.0)
            val expectedCount = noteCount
            runAt(time + STEAL_SECONDS) {
                if (noteCount == expectedCount) strike(newPitch, velocity, isNewString = true)
            }
        } else {
            // Strike the string again even if it is still ringing.
            strike(newPitch, velocity, isNewString = !isEnabled)
        }
    }

    /** A silent string must keep running while its key is held, because another note could make it ring. */
    private fun updateAutoDisable() {
        if (coupling != null) string1.setAutoDisableEnabled(!isHeld)
    }

    private fun strike(newPitch: Double, velocity: Double, isNewString: Boolean) {
        isEnabled = true
        updateAutoDisable()
        if (isNewString) {
            coupling?.clear()
            string1.clear()
            string2.clear()
            longitudinal.clear()
            val firstLevel = PianoPlayerControl.firstLevelAt(newPitch).toFloat()
            mixer.gain.set(0, firstLevel)
            mixer.gain.set(1, 1.0f - firstLevel)
            coupling?.firstLevel = firstLevel
            longitudinal.frequency.set(PianoPlayerControl.longitudinalFrequencyAt(newPitch))
            longitudinal.level.set(LONGITUDINAL_LEVEL)
        }
        // High strings are too short and light for this to be heard.
        longitudinal.isEnabled = newPitch < HIGHEST_LONGITUDINAL_PITCH
        mixer.gain.set(3, if (longitudinal.isEnabled) 1.0f else 0.0f)
        stealRamp.time.set(0.0)
        stealRamp.input.set(1.0)

        currentPitch = newPitch
        pitch.set(newPitch)
        control.strike(velocity)
        control.isKeyDown = isHeld
    }

    private fun runAt(time: Double, command: () -> Unit) {
        val engine = synthesisEngine
        if (engine != null) {
            engine.scheduleCommand(time, command)
        } else {
            command()
        }
    }

    override fun getOutputPort(): UnitOutputPort = mixer.output

    override fun getPitchPort(): UnitInputPort = pitch

    override fun usePreset(presetIndex: Int) {
        val preset = PRESETS[presetIndex % PRESETS.size]
        hardness.set(preset.hardness)
        brightness.set(preset.brightness)
        knock.set(preset.knock)
        decay.set(preset.decay)
        detune.set(preset.detune)
        stiffness.set(preset.stiffness)
    }

    companion object {
        /** Low enough for the bottom of the piano. */
        private const val MIN_FREQUENCY = 26.0

        private const val LONGITUDINAL_LEVEL = 2.0
        private const val HIGHEST_LONGITUDINAL_PITCH = 65.0

        private const val STEAL_SECONDS = 0.004

        internal val PRESETS = listOf(
            PianoPreset(
                name = "Grand", hardness = 0.5, brightness = 0.88, knock = 0.5,
                decay = 1.0, detune = 0.7, stiffness = 1.0,
            ),
            PianoPreset(
                name = "Upright", hardness = 0.6, brightness = 0.7, knock = 0.8,
                decay = 0.6, detune = 1.5, stiffness = 1.8,
            ),
            PianoPreset(
                name = "HonkyTonk", hardness = 0.75, brightness = 0.8, knock = 0.8,
                decay = 0.6, detune = 9.0, stiffness = 1.8,
            ),
        )

        val presetNames = PRESETS.map { it.name }.toTypedArray()

        fun getVoiceDescription(): VoiceDescription = MyVoiceDescription
    }

    private object MyVoiceDescription : VoiceDescription("Piano", presetNames) {
        override val voiceClassName: String
            get() = "com.softsynth.ksyn.instruments.PianoVoice"

        private val tags = arrayOf("physical", "strings", "keyboard")

        override fun createPitchedVoice(): PitchedVoice = PianoVoice()

        override fun createPolyphonicInstrument(
            synth: Synthesizer,
            numVoices: Int,
        ): PolyphonicInstrument = PianoInstrument(synth, numVoices)

        override fun getTags(presetIndex: Int): Array<String> = tags
    }
}
