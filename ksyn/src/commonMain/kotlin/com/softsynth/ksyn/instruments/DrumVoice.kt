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
import com.softsynth.ksyn.unitgen.MixerMono
import com.softsynth.ksyn.unitgen.ModalResonator
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.VoiceDescription

/**
 * Physical model of one drum.
 *
 * The head of the drum is a [ModalResonator]. Hitting a drum that is still ringing adds to its motion,
 * so rolls sound natural. The pitch of the note sets the tuning of the drum.
 *
 * Use a separate instrument for each drum, for example three instruments for three toms.
 * Then they can ring together. An instrument for this voice only has one voice.
 *
 * [Articulation.MUTE] is a hit with a hand resting on the head, which also stops a drum that is ringing.
 * [Articulation.SNAP] is a slap on a conga, or a rim shot on the drums that are played with sticks.
 * [Articulation.MARCATO] is a harder hit. The others are played as [Articulation.NORMAL].
 */
class DrumVoice : Circuit(), PitchedVoice {
    private val control = DrumPlayerControl()
    private val resonator = ModalResonator(control.modes)
    private val retuneRamp = LinearRamp()
    private val mixer = MixerMono(2) // the head and the click of the stick

    /** Tuning of the drum in semitones, including any pitch bend. */
    val pitch: UnitInputPort = control.pitch

    /** Scales the strength of the hit. */
    val amplitude: UnitInputPort = control.amplitude

    /** Hardness of the stick, from 0.0 to 1.0. A hard stick is brighter. */
    val hardness: UnitInputPort = control.hardness

    /** Where the drum is hit, from 0.0 at the center to 1.0 at the edge. */
    val position: UnitInputPort = control.position

    /** Level of the click when the stick hits, from 0.0 to 1.0. */
    val attack: UnitInputPort = control.attack

    /** Scales the time that the drum rings. */
    val decay: UnitInputPort = resonator.decay

    /** Makes high partials decay faster, like a cloth on the head. */
    val damping: UnitInputPort = resonator.damping

    /** How far the pitch falls after the hardest hit, in semitones. */
    val glide: UnitInputPort = resonator.glide

    // The state of the drum is only used by commands that are run by the synthesizer at the time of the note.
    private var noteCount = 0
    private var currentPitch = Double.NaN

    init {
        for (unit in listOf(control, resonator, retuneRamp, mixer)) add(unit)

        control.strike.connect(resonator.input)
        control.frequency.connect(resonator.frequency)
        resonator.output.connect(0, mixer.input, 0)
        control.click.connect(0, mixer.input, 1)
        retuneRamp.input.set(1.0)
        retuneRamp.output.connect(mixer.amplitude)

        addPort(pitch, "Pitch")
        addPort(amplitude, "Amplitude")
        addPort(hardness, "Hardness")
        addPort(position, "Position")
        addPort(attack, "Attack")
        addPort(decay, "Decay")
        addPort(damping, "Damping")
        addPort(glide, "Glide")

        pitch.setup(0.0, 48.0, 128.0)
        pitch.isValueAdded = true
        amplitude.setup(0.0, 1.0, 2.0)
        hardness.setup(0.0, 0.5, 1.0)
        position.setup(0.0, 0.4, 1.0)
        attack.setup(0.0, 0.5, 1.0)

        // Do not cut off the click if the head is damped.
        resonator.autoDisableQuietTime = 0.25
        resonator.setupAutoDisable(this)

        usePreset(0)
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
        val stroke = when (articulation) {
            Articulation.MUTE -> DrumStroke.MUTE
            Articulation.SNAP -> DrumStroke.SLAP
            Articulation.MARCATO -> DrumStroke.ACCENT
            else -> DrumStroke.NORMAL
        }
        // Wait until the note starts because a voice that was enabled early would disable itself.
        runAt(timeStamp.time) { startNote(pitch, amplitude.coerceIn(0.0, 1.0), stroke, timeStamp.time) }
    }

    /** Lifting the stick does not stop the sound. */
    override fun noteOff(timeStamp: TimeStamp) {}

    override fun setPitchBend(pitchBend: Double, timeStamp: TimeStamp) {
        runAt(timeStamp.time) { pitch.set(currentPitch + pitchBend) }
    }

    private fun startNote(newPitch: Double, velocity: Double, stroke: DrumStroke, time: Double) {
        noteCount++
        if (isEnabled && newPitch != currentPitch) {
            // Silence the drum because changing the tuning of a ringing drum makes a chirp.
            retuneRamp.time.set(RETUNE_SECONDS)
            retuneRamp.input.set(0.0)
            val expectedCount = noteCount
            runAt(time + RETUNE_SECONDS) {
                if (noteCount == expectedCount) hit(newPitch, velocity, stroke, isNewDrum = true)
            }
        } else {
            hit(newPitch, velocity, stroke, isNewDrum = !isEnabled)
        }
    }

    private fun hit(newPitch: Double, velocity: Double, stroke: DrumStroke, isNewDrum: Boolean) {
        isEnabled = true
        if (isNewDrum) {
            control.clear()
            resonator.clear()
        }
        retuneRamp.time.set(0.0)
        retuneRamp.input.set(1.0)
        currentPitch = newPitch
        pitch.set(newPitch)
        control.strike(velocity, stroke)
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
        val preset = DrumPreset.ALL[presetIndex % DrumPreset.ALL.size]
        control.preset = preset
        hardness.set(preset.hardness)
        position.set(preset.position)
        attack.set(preset.attack)
        decay.set(1.0)
        damping.set(0.0)
        glide.set(preset.glide)
    }

    companion object {
        private const val RETUNE_SECONDS = 0.004

        val presetNames = DrumPreset.ALL.map { it.name }.toTypedArray()

        fun getVoiceDescription(): VoiceDescription = MyVoiceDescription
    }

    private object MyVoiceDescription : VoiceDescription("Drum", presetNames) {
        override val voiceClassName: String
            get() = "com.softsynth.ksyn.instruments.DrumVoice"

        private val tags = arrayOf("physical", "drum", "percussion")

        override fun createPitchedVoice(): PitchedVoice = DrumVoice()

        /** Each instrument is one drum, and every hit is on the same head, so [numVoices] is ignored. */
        override fun createPolyphonicInstrument(
            synth: Synthesizer,
            numVoices: Int,
        ): PolyphonicInstrument = PolyphonicInstrument(synth, arrayOf(createPitchedVoice()))

        override fun getTags(presetIndex: Int): Array<String> = tags
    }
}
