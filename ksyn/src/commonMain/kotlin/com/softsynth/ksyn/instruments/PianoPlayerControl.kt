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
import com.softsynth.ksyn.dsp.BiquadLowPass
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.dsp.PianoSoundboard
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.math.AudioMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Hammer, damper and pedal for the strings of a [PianoVoice].
 *
 * The hammer plays the strike of the [PianoSoundboard] into the strings, through filters for the felt.
 * The knock of the hammer goes straight to the output.
 *
 * The methods must only be called in a synthesizer command.
 */
internal class PianoPlayerControl : UnitGenerator() {
    /** In semitones, where 60.0 is middle C. */
    val pitch = UnitInputPort("Pitch", 60.0)
    val amplitude = UnitInputPort("Amplitude", 1.0)
    val hardness = UnitInputPort("Hardness", 0.5)
    val brightness = UnitInputPort("Brightness", 0.5)
    val knockLevel = UnitInputPort("Knock", 0.5)
    val detune = UnitInputPort("Detune", 1.0)
    val decay = UnitInputPort("Decay", 1.0)
    val stiffness = UnitInputPort("Stiffness", 1.0)
    val sustainPedal = UnitInputPort("SustainPedal")

    /** Drives the strings. */
    val strike = UnitOutputPort("Strike")

    /** Sound of the hammer hitting the piano, for the output. */
    val knock = UnitOutputPort("KnockOutput")

    // The first waveguide rings longer than the second.
    val inharmonicity1 = UnitOutputPort("Inharmonicity1")
    val inharmonicity2 = UnitOutputPort("Inharmonicity2")
    val brightness1 = UnitOutputPort("Brightness1")
    val brightness2 = UnitOutputPort("Brightness2")
    val frequency1 = UnitOutputPort("Frequency1")
    val frequency2 = UnitOutputPort("Frequency2")
    val decay1 = UnitOutputPort("Decay1")
    val decay2 = UnitOutputPort("Decay2")

    /** True if the player is holding the key down. */
    var isKeyDown = false

    private val slopeFilter = OnePoleLowPass()
    private val feltFilter1 = BiquadLowPass()
    private val feltFilter2 = BiquadLowPass()
    private val rumbleFilter1 = OnePoleLowPass()
    private val rumbleFilter2 = OnePoleLowPass()
    private var strikeTable = FloatArray(0)
    private var knockTable = FloatArray(0)
    private var position = 0
    private var strikeDelay = 0
    private var strikeGain = 0.0f
    private var knockGain = 0.0f
    private var strikeVelocity = 0.0
    private var isStrikePending = false

    /** True if the damper is touching the strings. */
    var isDamped = false
        private set

    private var blockPitch = Double.NaN
    private var blockDetune = Double.NaN

    init {
        for (port in listOf(pitch, amplitude, hardness, brightness, knockLevel)) addPort(port)
        for (port in listOf(detune, decay, stiffness, sustainPedal)) addPort(port)
        for (port in listOf(strike, knock, inharmonicity1, inharmonicity2, brightness1, brightness2)) addPort(port)
        for (port in listOf(frequency1, frequency2, decay1, decay2)) addPort(port)
    }

    /** @param velocity from 0.0 to 1.0 */
    fun strike(velocity: Double) {
        strikeVelocity = velocity
        isKeyDown = true
        // The ports will be up to date when this unit generates.
        isStrikePending = true
    }

    override fun generate() {
        val currentPitch = pitch.getValues()[0].toDouble()
        val currentDetune = detune.getValues()[0].toDouble()
        if (currentPitch != blockPitch || currentDetune != blockDetune) {
            blockPitch = currentPitch
            blockDetune = currentDetune
            val offset = 0.01 * currentDetune
            fill(frequency1, AudioMath.pitchToFrequency(currentPitch - offset))
            fill(frequency2, AudioMath.pitchToFrequency(currentPitch + offset))
        }
        // These small differences make each pair of partials beat at its own rate.
        val currentInharmonicity = stiffness.getValues()[0] * inharmonicityAt(currentPitch)
        fill(inharmonicity1, currentInharmonicity)
        fill(inharmonicity2, currentInharmonicity * SECOND_INHARMONICITY_RATIO)
        val currentBrightness = brightness.getValues()[0].toDouble()
        fill(brightness1, currentBrightness + FIRST_BRIGHTNESS_OFFSET)
        fill(brightness2, currentBrightness + SECOND_BRIGHTNESS_OFFSET)
        updateDecay(currentPitch)
        if (isStrikePending) {
            isStrikePending = false
            startStrike(currentPitch)
        }
        playStrike()
        playKnock()
        position += Synthesizer.FRAMES_PER_BLOCK
    }

    private fun updateDecay(pitch: Double) {
        isDamped = !isKeyDown && sustainPedal.getValues()[0] < 0.5f && pitch < LOWEST_UNDAMPED_PITCH
        val seconds = BASS_DECAY * 2.0.pow((BOTTOM_PITCH - pitch) / DECAY_HALVING_SEMITONES)
        val fast = decay.getValues()[0] * max(MIN_DECAY, seconds)
        // High notes have a quick decay and then ring very quietly for much longer.
        val ratio = SLOW_DECAY_RATIO * 2.0.pow(max(0.0, pitch - SPLIT_PITCH) / RATIO_DOUBLING_SEMITONES)
        val slow = fast * min(ratio, MAX_DECAY_RATIO)
        val damped = BASS_DAMPED_DECAY * 2.0.pow((BOTTOM_PITCH - pitch) / DAMPED_HALVING_SEMITONES)
        fill(decay1, if (isDamped) min(damped, slow) else slow)
        fill(decay2, if (isDamped) min(damped, fast) else fast)
    }

    private fun startStrike(pitch: Double) {
        val soundboard = PianoSoundboard.get(frameRate)
        strikeTable = soundboard.strikeFor(pitch)
        knockTable = soundboard.knock
        position = 0
        val frequency = AudioMath.pitchToFrequency(pitch)
        val treble = ((pitch - BASS_STRIKE_PITCH) / 12.0).coerceIn(0.0, 1.0)
        val strikePosition = BASS_STRIKE_POSITION + (treble * (TREBLE_STRIKE_POSITION - BASS_STRIKE_POSITION))
        strikeDelay = (strikePosition * frameRate / frequency).toInt().coerceAtLeast(1)

        // The felt gets stiffer when it hits the string harder, so loud notes are brighter.
        // The small hammers of the high notes change less.
        val smallness = ((pitch - TREBLE_PITCH) / 12.0).coerceIn(0.0, 1.0)
        val velocityOctaves = BASS_VELOCITY_OCTAVES + (smallness * (TREBLE_VELOCITY_OCTAVES - BASS_VELOCITY_OCTAVES))
        val octaves = (velocityOctaves * (strikeVelocity - 0.6)) +
                (HARDNESS_OCTAVES * (hardness.getValues()[0] - 0.5))
        // In the octave above middle C and a little higher, the upper partials get weaker more gradually.
        // So use one filter with a lower cutoff, and move the other one out of the way.
        val gradual = max(0.0, 1.0 - (abs(pitch - GRADUAL_PITCH) / GRADUAL_WIDTH))
        val trebleOctaves = (max(0.0, pitch - TREBLE_PITCH) / 12.0) + (GRADUAL_CUTOFF_OCTAVES * gradual)
        // A cutoff that is too far below the fundamental would leave nothing but the knock.
        val cutoff = max(
            BASS_CUTOFF * 2.0.pow(octaves - trebleOctaves),
            frequency * max(MIN_CUTOFF_RATIO, TREBLE_CUTOFF_RATIO * 2.0.pow(octaves))
        ).coerceAtMost(MAX_CUTOFF)
        feltFilter1.setCutoff(cutoff, frameRate, FELT_Q)
        feltFilter2.setCutoff(cutoff * 2.0.pow(gradual * GRADUAL_SPREAD_OCTAVES), frameRate, FELT_Q)
        // The partials get weaker by 6 dB per octave.
        slopeFilter.setCutoff(max(SLOPE_CUTOFF, 0.5 * frequency), frameRate)
        val rumbleCutoff = max(RUMBLE_CUTOFF, 0.3 * frequency)
        rumbleFilter1.setCutoff(rumbleCutoff, frameRate)
        rumbleFilter2.setCutoff(rumbleCutoff, frameRate)

        // The filters should only change the tone, so compensate for the loss at the fundamental.
        val omega = 2.0 * PI * frequency / frameRate
        val filterGain = slopeFilter.gainAt(omega) * feltFilter1.gainAt(omega) * feltFilter2.gainAt(omega)
        // A short string passes the bridge more often, so it is louder for the same strike.
        // But high notes decay quickly, so they need to start louder.
        val evenness = 2.0.pow((60.0 - pitch) / LEVEL_DOUBLING_SEMITONES) *
                2.0.pow((pitch.coerceIn(TREBLE_PITCH, TOP_BOOST_PITCH) - TREBLE_PITCH) / TREBLE_BOOST_SEMITONES)
        val loudness = strikeVelocity.pow(1.4)
        strikeGain = (STRIKE_LEVEL * loudness * evenness / filterGain).toFloat()
        knockGain = (KNOCK_LEVEL * loudness * knockLevel.getValues()[0]).toFloat()
    }

    /** The hammer hits near the end of the string, which weakens the partials that have a node there. */
    private fun playStrike() {
        val outputs = strike.getValues()
        if (position >= strikeTable.size + strikeDelay + FELT_TAIL_FRAMES) {
            outputs.fill(0.0f)
            return
        }
        val gain = strikeGain * amplitude.getValues()[0]
        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            val direct = valueAt(strikeTable, position + i)
            val reflected = REFLECTION * valueAt(strikeTable, position + i - strikeDelay)
            val sloped = slopeFilter.process((direct - reflected) * gain)
            var x = feltFilter2.process(feltFilter1.process(sloped))
            // The soundboard cannot radiate the lowest frequencies. This also removes a click from high notes.
            x -= rumbleFilter1.process(x)
            x -= rumbleFilter2.process(x)
            outputs[i] = x
        }
    }

    private fun playKnock() {
        val outputs = knock.getValues()
        if (position >= knockTable.size) {
            outputs.fill(0.0f)
            return
        }
        // Fade out before the damped string disables the voice.
        if (isDamped) knockGain *= KNOCK_DAMPING
        val gain = knockGain * amplitude.getValues()[0]
        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            outputs[i] = gain * valueAt(knockTable, position + i)
        }
    }

    private fun valueAt(table: FloatArray, index: Int): Float =
        if (index >= 0 && index < table.size) table[index] else 0.0f

    private fun fill(port: UnitOutputPort, value: Double) {
        port.getValues().fill(value.toFloat())
    }

    companion object {
        // Many of these were chosen by comparing the partials with recordings of grand pianos.

        private const val BOTTOM_PITCH = 21.0

        /** The highest strings of a piano do not have dampers. */
        private const val LOWEST_UNDAMPED_PITCH = 90.0

        // Decay times are in seconds for 60 dB. The second waveguide loses energy faster than the first.
        private const val BASS_DECAY = 34.0
        private const val MIN_DECAY = 0.45
        private const val DECAY_HALVING_SEMITONES = 11.5
        private const val SLOW_DECAY_RATIO = 1.8
        private const val MAX_DECAY_RATIO = 6.0

        /** Above this pitch the two waveguides become more different. */
        private const val SPLIT_PITCH = 48.0
        private const val RATIO_DOUBLING_SEMITONES = 20.0

        /** The first waveguide is quieter, so it is heard after the second one decays. */
        private const val FIRST_LEVEL = 0.45
        private const val LEVEL_HALVING_SEMITONES = 10.5
        private const val BASS_DAMPED_DECAY = 0.35
        private const val DAMPED_HALVING_SEMITONES = 36.0

        // Differences in tone between the two waveguides.
        private const val FIRST_BRIGHTNESS_OFFSET = 0.06
        private const val SECOND_BRIGHTNESS_OFFSET = -0.08
        private const val SECOND_INHARMONICITY_RATIO = 1.1

        // Where the hammer hits, as a fraction of the length of the string.
        private const val BASS_STRIKE_PITCH = 60.0
        private const val BASS_STRIKE_POSITION = 0.115
        private const val TREBLE_STRIKE_POSITION = 0.19

        /** The wave that reflects from the end is weaker, so the weakest partials are not silent. */
        private const val REFLECTION = 0.85f

        // Cutoff of the filter for the felt, at a medium velocity and hardness.
        private const val BASS_CUTOFF = 4000.0
        private const val MAX_CUTOFF = 9000.0
        private const val TREBLE_PITCH = 66.0

        // For high notes, the cutoff is relative to the fundamental.
        private const val TREBLE_CUTOFF_RATIO = 0.6
        private const val MIN_CUTOFF_RATIO = 0.4
        private const val GRADUAL_PITCH = 77.0
        private const val GRADUAL_WIDTH = 10.0
        private const val GRADUAL_CUTOFF_OCTAVES = 0.4
        private const val GRADUAL_SPREAD_OCTAVES = 3.0
        private const val BASS_VELOCITY_OCTAVES = 5.0
        private const val TREBLE_VELOCITY_OCTAVES = 2.5
        private const val HARDNESS_OCTAVES = 3.0
        private const val FELT_Q = 0.5

        private const val SLOPE_CUTOFF = 50.0
        private const val RUMBLE_CUTOFF = 50.0

        /** For each block of frames. */
        private const val KNOCK_DAMPING = 0.99f

        /** Enough time for the filters to stop ringing. */
        private const val FELT_TAIL_FRAMES = 1000

        private const val LEVEL_DOUBLING_SEMITONES = 17.0
        private const val TREBLE_BOOST_SEMITONES = 40.0
        private const val TOP_BOOST_PITCH = 84.0
        private const val STRIKE_LEVEL = 12.0
        private const val KNOCK_LEVEL = 0.0175

        /** @return level of the waveguide that rings longer, the other is 1.0 minus this */
        fun firstLevelAt(pitch: Double): Double =
            FIRST_LEVEL * 2.0.pow(-max(0.0, pitch - SPLIT_PITCH) / LEVEL_HALVING_SEMITONES)

        /** @return frequency of the lowest longitudinal resonance of a typical string */
        fun longitudinalFrequencyAt(pitch: Double): Double = 790.0 * 2.0.pow((pitch - 24.0) / 17.0)

        /** Typical stiffness of piano strings. It is lowest in the bass and highest in the treble. */
        fun inharmonicityAt(pitch: Double): Double =
            exp((0.0926 * pitch) - 13.64).coerceAtMost(0.01) + exp((-0.104 * pitch) - 6.82)
    }
}
