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
import com.softsynth.ksyn.unitgen.EnvelopeAttackDecay
import com.softsynth.ksyn.unitgen.EnvelopeDAHDSR
import com.softsynth.ksyn.unitgen.LinearRamp
import com.softsynth.ksyn.unitgen.Multiply
import com.softsynth.ksyn.unitgen.PitchToFrequency
import com.softsynth.ksyn.unitgen.ReedPipe
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.VoiceDescription
import com.softsynth.math.AudioMath

/**
 * Physical model of a reed instrument, such as a clarinet, oboe, bassoon or saxophone,
 * using a [ReedPipe] with envelopes that shape the breath according to the [Articulation].
 *
 * A reed instrument plays one note at a time. A new note takes over from the previous one.
 * It is tongued unless it is [Articulation.LEGATO] and the previous note is still held,
 * in which case the pitch changes while the air keeps flowing.
 *
 * This voice does not have the fixed resonances of the instrument body.
 * Those are added by [ReedInstrument], which is what [getVoiceDescription] creates.
 */
class ReedVoice : Circuit(), PitchedVoice {

    /**
     * @property conicity shape of the bore, see [ReedPipe.conicity]
     * @property vibratoDepth in semitones
     * @property attackScale larger instruments need more time
     */
    internal class ReedPreset(
        val name: String,
        val conicity: Double,
        val reedStiffness: Double,
        val brightness: Double,
        val breathNoise: Double,
        val vibratoDepth: Double,
        val attackScale: Double,
        val bodySize: Double,
        val bodyMix: Double,
    )

    /**
     * How to play one note. Times are in seconds.
     * The decay and release times are for the full range of an envelope, from 0 dB to -90 dB.
     * The reed stops as soon as the breath drops below about 0.5, so the breath fades slowly.
     *
     * @property attack time for the breath to reach [breath]
     * @property hold time at full breath before the decay
     * @property speakPeriods additional periods to hold so that low notes have time to speak
     * @property sustain level after the decay, or zero for a note that ends by itself
     * @property breath pressure relative to the pressure for a normal note
     * @property swell time for the loudness to reach its peak
     * @property tongue level of the noise when the tongue releases the reed
     * @property flutterRate frequency in Hz of a rapid modulation of the breath, or zero for vibrato
     */
    private class Style(
        val attack: Double = 0.020,
        val hold: Double = 0.0,
        val speakPeriods: Double = 0.0,
        val breathDecay: Double = 0.5,
        val breathSustain: Double = 0.95,
        val breathRelease: Double = 0.35,
        val breath: Double = 1.0,
        val swell: Double = 0.006,
        val loudness: Double = 1.0,
        val loudnessDecay: Double = 0.8,
        val sustain: Double = 0.88,
        val loudnessRelease: Double = 0.28,
        val tongue: Double = 0.12,
        val tongueAttack: Double = 0.005,
        val tongueDecay: Double = 0.10,
        val brightness: Double = 1.0,
        val noise: Double = 1.0,
        val flutterRate: Double = 0.0,
        val flutterDepth: Double = 0.0,
    ) {
        /** True if the note lasts until it is released. */
        val isSustained: Boolean
            get() = sustain > 0.0
    }

    private val notePitch = LinearRamp()
    private val p2f = PitchToFrequency()
    private val tongueEnvelope = EnvelopeAttackDecay()
    private val control = ReedPlayerControl()
    private val breathEnvelope = EnvelopeDAHDSR()
    private val loudnessEnvelope = EnvelopeDAHDSR()
    private val brightnessScaler = Multiply()
    private val noiseScaler = Multiply()
    private val reedPipe = ReedPipe(minFrequency = MIN_FREQUENCY)
    private val outputGain = Multiply()

    /**
     * Offset in semitones that is added to the pitch of the note.
     * This can be used for pitch bend and for external modulation.
     */
    val pitch: UnitInputPort = p2f.input

    /** Loudness of the note. This is set by noteOn(). */
    val amplitude: UnitInputPort = control.amplitude

    /** See [ReedPipe.brightness]. */
    val brightness: UnitInputPort = brightnessScaler.inputA

    /** See [ReedPipe.breathNoise]. */
    val breathNoise: UnitInputPort = noiseScaler.inputA

    /** See [ReedPipe.conicity]. */
    val conicity: UnitInputPort = reedPipe.conicity

    /** See [ReedPipe.reedStiffness]. */
    val reedStiffness: UnitInputPort = reedPipe.reedStiffness

    /** Depth of the vibrato in semitones. */
    val vibratoDepth: UnitInputPort = control.vibratoDepth

    /** Rate of the vibrato in Hz. */
    val vibratoRate: UnitInputPort = control.vibratoRate

    private var activePreset = PRESETS[0]

    // The state of the note is only used by commands that are run by the synthesizer at the time of the note.
    private var noteCount = 0
    private var currentPitch = 60.0
    private var currentArticulation = Articulation.NORMAL
    private var isHeld = false

    init {
        for (unit in listOf(
            notePitch, tongueEnvelope, control, p2f, breathEnvelope, loudnessEnvelope,
            brightnessScaler, noiseScaler, reedPipe, outputGain
        )) {
            add(unit)
        }

        // Pitch is the sum of the note, the vibrato and the value or connections of the port.
        notePitch.input.set(currentPitch)
        notePitch.output.connect(p2f.input)
        control.pitchOffset.connect(p2f.input)
        p2f.input.isValueAdded = true
        p2f.output.connect(reedPipe.frequency)

        // The tongue stops the reed, and then makes a puff of noise when it lets go.
        tongueEnvelope.output.connect(control.tongue)
        control.tongueNoise.connect(reedPipe.input)

        control.pressureLevel.connect(breathEnvelope.amplitude)
        breathEnvelope.output.connect(reedPipe.breathPressure)
        control.loudnessLevel.connect(loudnessEnvelope.amplitude)

        brightnessScaler.inputB.set(1.0)
        brightnessScaler.output.connect(reedPipe.brightness)
        noiseScaler.inputB.set(1.0)
        noiseScaler.output.connect(reedPipe.breathNoise)

        reedPipe.output.connect(outputGain.inputA)
        loudnessEnvelope.output.connect(outputGain.inputB)

        addPort(pitch, "Pitch")
        addPort(amplitude, "Amplitude")
        addPort(brightness, "Brightness")
        addPort(breathNoise, "BreathNoise")
        addPort(conicity, "Conicity")
        addPort(reedStiffness, "ReedStiffness")
        addPort(vibratoDepth, "VibratoDepth")
        addPort(vibratoRate, "VibratoRate")

        pitch.setup(-24.0, 0.0, 24.0)
        amplitude.setup(0.0, 0.5, 2.0)
        brightness.setup(reedPipe.brightness)
        breathNoise.setup(0.0, 0.03, 0.3)
        vibratoDepth.setup(0.0, 0.0, 1.0)
        vibratoRate.setup(0.1, 5.0, 10.0)

        reedPipe.setupAutoDisable(this)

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
        // Wait until the note starts because what we do depends on whether another note is still held.
        // Also a voice that was enabled early would be silent and disable itself.
        runAt(timeStamp.time) {
            startNote(pitch, amplitude.coerceIn(0.0, 1.0), articulation, timeStamp.time)
        }
    }

    override fun noteOff(timeStamp: TimeStamp) {
        runAt(timeStamp.time) { endNote(timeStamp.time) }
    }

    override fun setPitchBend(pitchBend: Double, timeStamp: TimeStamp) {
        pitch.set(pitchBend, timeStamp)
    }

    private fun startNote(newPitch: Double, amplitude: Double, articulation: Articulation, time: Double) {
        isEnabled = true
        noteCount++

        val style = getStyle(articulation)
        val isSlurred = articulation == Articulation.LEGATO && isHeld && getStyle(currentArticulation).isSustained
        currentPitch = newPitch
        currentArticulation = articulation

        pitch.set(0.0) // clear any pitch bend
        if (articulation == Articulation.SCOOP) {
            slidePitch(newPitch - SCOOP_SEMITONES, 0.0)
            runLater(time + SCOOP_DELAY_SECONDS) { slidePitch(newPitch, SCOOP_SECONDS) }
        } else {
            slidePitch(newPitch, if (isSlurred) SLUR_SECONDS else 0.0)
        }

        val pressure = (MIN_BREATH + (BREATH_RANGE * amplitude)) * style.breath
        control.pressure = pressure.coerceIn(MIN_BREATH, MAX_BREATH).toFloat()
        this.amplitude.set((MIN_LOUDNESS + ((1.0 - MIN_LOUDNESS) * amplitude)) * style.loudness)
        configureEnvelopes(style, newPitch)
        brightnessScaler.inputB.set(style.brightness)
        noiseScaler.inputB.set(style.noise)

        if (!isSlurred) {
            // The tongue only needs to stop the reed if the previous note is held or is still fading.
            if (breathEnvelope.output.getValues()[0] > BREATH_FLOWING) {
                control.stopReed(style.attack * activePreset.attackScale)
            }
            // The previous note may still be ringing, so change the pitch after it has stopped.
            reedPipe.holdTuningUntilClear()
            control.tongueLevel = style.tongue.toFloat()
            tongueEnvelope.attack.set(style.tongueAttack)
            tongueEnvelope.decay.set(style.tongueDecay)
            tongueEnvelope.input.trigger()
            breathEnvelope.input.on()
            loudnessEnvelope.input.on()
            if (style.flutterRate > 0.0) {
                control.startFlutter(style.flutterRate, style.flutterDepth)
            } else {
                control.startVibrato()
            }
        }
        isHeld = true
    }

    private fun endNote(time: Double) {
        if (!isHeld) return
        isHeld = false
        when (currentArticulation) {
            Articulation.FALL -> slideAway(-FALL_SEMITONES, time)
            Articulation.DOIT -> slideAway(DOIT_SEMITONES, time)
            else -> {
                breathEnvelope.input.off()
                loudnessEnvelope.input.off()
            }
        }
        control.stopModulation()
    }

    /** Slide away from the pitch while the sound fades. */
    private fun slideAway(semitones: Double, time: Double) {
        slidePitch(currentPitch + semitones, SLIDE_AWAY_SECONDS)
        loudnessEnvelope.release.set(SLIDE_AWAY_RELEASE)
        loudnessEnvelope.input.off()
        // Keep blowing during the slide.
        runLater(time + SLIDE_AWAY_SECONDS) { breathEnvelope.input.off() }
    }

    private fun slidePitch(target: Double, seconds: Double) {
        notePitch.time.set(seconds)
        notePitch.input.set(target)
    }

    private fun configureEnvelopes(style: Style, pitch: Double) {
        val hold = style.hold + (style.speakPeriods / AudioMath.pitchToFrequency(pitch))
        val scale = activePreset.attackScale

        breathEnvelope.attack.set(style.attack * scale)
        breathEnvelope.hold.set(hold)
        breathEnvelope.decay.set(style.breathDecay)
        breathEnvelope.sustain.set(if (style.isSustained) style.breathSustain else 0.0)
        breathEnvelope.release.set(style.breathRelease)

        loudnessEnvelope.attack.set(style.swell)
        loudnessEnvelope.hold.set(hold + (style.attack * scale))
        loudnessEnvelope.decay.set(style.loudnessDecay)
        loudnessEnvelope.sustain.set(style.sustain)
        loudnessEnvelope.release.set(style.loudnessRelease)
    }

    /** Make the noise repeatable for a test. */
    internal fun setNoiseSeed(seed: Int) {
        reedPipe.turbulence.setSeed(seed)
        control.random.setSeed(seed + 1)
    }

    private fun runAt(time: Double, command: () -> Unit) {
        val engine = synthesisEngine
        if (engine != null) {
            engine.scheduleCommand(time, command)
        } else {
            command()
        }
    }

    /** Run the command later unless another note has started. */
    private fun runLater(time: Double, command: () -> Unit) {
        val expectedCount = noteCount
        runAt(time) {
            if (noteCount == expectedCount) command()
        }
    }

    override fun getOutputPort(): UnitOutputPort = outputGain.output

    override fun getPitchPort(): UnitInputPort = pitch

    override fun usePreset(presetIndex: Int) {
        val preset = PRESETS[presetIndex % PRESETS.size]
        activePreset = preset
        conicity.set(preset.conicity)
        reedStiffness.set(preset.reedStiffness)
        brightness.set(preset.brightness)
        breathNoise.set(preset.breathNoise)
        vibratoDepth.set(preset.vibratoDepth)
        vibratoRate.set(VIBRATO_RATE)
    }

    companion object {
        /** Low enough for the bottom of the baritone sax and bassoon, plus a fall. */
        private const val MIN_FREQUENCY = 40.0

        // The reed is silent below 0.5 and is reliable from 0.6 to 0.95.
        private const val MIN_BREATH = 0.62
        private const val BREATH_RANGE = 0.28
        private const val MAX_BREATH = 0.94
        private const val BREATH_FLOWING = 0.1f

        /** Loudness of the softest note relative to the loudest. The breath adds a little more range. */
        private const val MIN_LOUDNESS = 0.2

        private const val SLUR_SECONDS = 0.010
        private const val SCOOP_SEMITONES = 2.0
        private const val SCOOP_DELAY_SECONDS = 0.05
        private const val SCOOP_SECONDS = 0.12
        private const val FALL_SEMITONES = 9.0
        private const val DOIT_SEMITONES = 7.0
        private const val SLIDE_AWAY_SECONDS = 0.35
        private const val SLIDE_AWAY_RELEASE = 1.4

        private const val VIBRATO_RATE = 5.0

        private val NORMAL_STYLE = Style()
        private val MUTE_STYLE = Style(
            attack = 0.035, breath = 0.90, loudness = 0.45, brightness = 0.35, noise = 1.5, tongue = 0.04,
        )
        private val STACCATO_STYLE = Style(
            attack = 0.008, hold = 0.055, speakPeriods = 6.0, breath = 1.08,
            breathDecay = 0.40, loudnessDecay = 0.30, sustain = 0.0,
        )
        private val STACCATISSIMO_STYLE = Style(
            attack = 0.005, hold = 0.020, speakPeriods = 6.0, breath = 1.12, loudness = 1.1,
            breathDecay = 0.25, loudnessDecay = 0.18, sustain = 0.0, tongue = 0.16,
        )
        private val TENUTO_STYLE = Style(
            breathSustain = 1.0, breathRelease = 0.50, sustain = 1.0, loudnessRelease = 0.40, tongue = 0.08,
        )
        private val SON_FILE_STYLE = Style(
            attack = 0.030, breathSustain = 1.0, breathRelease = 1.5, breath = 0.95,
            swell = 0.80, loudness = 1.1, loudnessDecay = 8.0, sustain = 0.35, loudnessRelease = 0.80, tongue = 0.02,
        )
        private val MARCATO_STYLE = Style(
            attack = 0.008, hold = 0.09, speakPeriods = 4.0, breath = 1.15, loudness = 1.4,
            breathDecay = 3.0, breathSustain = 0.85, loudnessDecay = 1.5, sustain = 0.55, tongue = 0.25,
        )
        private val LEGATO_STYLE = Style(breathSustain = 1.0, sustain = 0.95, tongue = 0.05)
        private val FLUTTER_STYLE = Style(noise = 1.5, flutterRate = 25.0, flutterDepth = 0.40)
        private val GROWL_STYLE = Style(
            breath = 1.05, noise = 3.0, flutterRate = 90.0, flutterDepth = 0.30,
        )
        private val SLAP_STYLE = Style(
            attack = 0.002, hold = 0.005, speakPeriods = 4.0, breath = 1.2, loudness = 1.3,
            breathDecay = 0.20, loudnessDecay = 0.25, sustain = 0.0,
            tongue = 0.9, tongueAttack = 0.001, tongueDecay = 0.05,
        )

        private fun getStyle(articulation: Articulation): Style = when (articulation) {
            Articulation.NORMAL -> NORMAL_STYLE
            Articulation.MUTE -> MUTE_STYLE
            Articulation.STACCATO -> STACCATO_STYLE
            Articulation.STACCATISSIMO -> STACCATISSIMO_STYLE
            Articulation.PIZZICATO -> STACCATO_STYLE // The MIDI profile uses staccato if there is no pizzicato.
            Articulation.TENUTO -> TENUTO_STYLE
            Articulation.SON_FILE -> SON_FILE_STYLE
            Articulation.MARCATO -> MARCATO_STYLE
            Articulation.LEGATO -> LEGATO_STYLE
            Articulation.TREMOLO -> FLUTTER_STYLE
            Articulation.GROWL -> GROWL_STYLE
            Articulation.SNAP -> SLAP_STYLE
            Articulation.SCOOP,
            Articulation.FALL,
            Articulation.DOIT -> NORMAL_STYLE // The pitch is handled by startNote() and endNote().
        }

        internal val PRESETS = listOf(
            ReedPreset(
                name = "Clarinet",
                conicity = 0.0,
                reedStiffness = 0.55,
                brightness = 0.55,
                breathNoise = 0.03,
                vibratoDepth = 0.0, // Classical clarinet players do not use vibrato.
                attackScale = 1.0,
                bodySize = 1.0,
                bodyMix = 0.10,
            ),
            ReedPreset(
                name = "BassClarinet",
                conicity = 0.0,
                reedStiffness = 0.55,
                brightness = 0.60,
                breathNoise = 0.03,
                vibratoDepth = 0.0,
                attackScale = 1.3,
                bodySize = 2.0,
                bodyMix = 0.10,
            ),
            ReedPreset(
                name = "Oboe",
                conicity = 1.0,
                reedStiffness = 0.75,
                brightness = 0.95,
                breathNoise = 0.02,
                vibratoDepth = 0.12,
                attackScale = 1.0,
                bodySize = 1.0,
                bodyMix = 0.35,
            ),
            ReedPreset(
                name = "EnglishHorn",
                conicity = 1.0,
                reedStiffness = 0.72,
                brightness = 0.80,
                breathNoise = 0.02,
                vibratoDepth = 0.12,
                attackScale = 1.1,
                bodySize = 1.35,
                bodyMix = 0.35,
            ),
            ReedPreset(
                name = "Bassoon",
                conicity = 0.9,
                reedStiffness = 0.65,
                brightness = 0.70,
                breathNoise = 0.03,
                vibratoDepth = 0.10,
                attackScale = 1.3,
                bodySize = 2.3,
                bodyMix = 0.30,
            ),
            ReedPreset(
                name = "AltoSax",
                conicity = 1.0,
                reedStiffness = 0.60,
                brightness = 0.80,
                breathNoise = 0.04,
                vibratoDepth = 0.15,
                attackScale = 1.0,
                bodySize = 1.3,
                bodyMix = 0.15,
            ),
            ReedPreset(
                name = "TenorSax",
                conicity = 0.97,
                reedStiffness = 0.60,
                brightness = 0.78,
                breathNoise = 0.05,
                vibratoDepth = 0.18,
                attackScale = 1.1,
                bodySize = 1.8,
                bodyMix = 0.15,
            ),
            ReedPreset(
                name = "BaritoneSax",
                conicity = 0.92,
                reedStiffness = 0.62,
                brightness = 0.78,
                breathNoise = 0.05,
                vibratoDepth = 0.12,
                attackScale = 1.3,
                bodySize = 2.6,
                bodyMix = 0.15,
            ),
        )

        val presetNames = PRESETS.map { it.name }.toTypedArray()

        fun getVoiceDescription(): VoiceDescription = MyVoiceDescription
    }

    private object MyVoiceDescription : VoiceDescription("Reed", presetNames) {
        override val voiceClassName: String
            get() = "com.softsynth.ksyn.instruments.ReedVoice"

        private val tags = arrayOf("physical", "winds", "reed")

        override fun createPitchedVoice(): PitchedVoice = ReedVoice()

        /** A reed instrument only plays one note at a time so [numVoices] is ignored. */
        override fun createPolyphonicInstrument(
            synth: Synthesizer,
            numVoices: Int,
        ): PolyphonicInstrument = ReedInstrument(synth)

        override fun getTags(presetIndex: Int): Array<String> = tags
    }
}
