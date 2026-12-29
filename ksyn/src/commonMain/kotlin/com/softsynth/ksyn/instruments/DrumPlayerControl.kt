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
import com.softsynth.ksyn.dsp.MalletPulse
import com.softsynth.ksyn.dsp.MembraneModes
import com.softsynth.ksyn.dsp.ModeSet
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.dsp.StickAttack
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.math.AudioMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Hits a drum. It calculates the [modes] of the head for each hit, and plays the stick.
 */
internal class DrumPlayerControl : UnitGenerator() {
    val pitch = UnitInputPort("Pitch", 48.0)
    val amplitude = UnitInputPort("Amplitude", 1.0)
    val hardness = UnitInputPort("Hardness", 0.5)
    val position = UnitInputPort("Position", 0.4)
    val attack = UnitInputPort("Attack", 0.5)

    /** Force of the stick on the head. */
    val strike = UnitOutputPort("Strike")

    /** Click of the stick, which is heard directly. */
    val click = UnitOutputPort("Click")
    val frequency = UnitOutputPort("Frequency")

    /** Used by the resonator. */
    val modes = ModeSet(MembraneModes.MAX_MODES)

    /** Kind of drum. This takes effect on the next hit. */
    var preset: DrumPreset = DrumPreset.ALL[0]

    private val pulse = MalletPulse()
    private val clickFilter1 = OnePoleLowPass()
    private val clickFilter2 = OnePoleLowPass()
    private var clickTable = FloatArray(0)
    private var clickPosition = 0
    private var clickGain = 0.0f
    private var clickDecay = 1.0f

    private var isStrikePending = false
    private var strikeVelocity = 0.0
    private var stroke = DrumStroke.NORMAL

    // The shapes of the modes where the stick hits. They are only calculated when the position changes.
    private val shapes = DoubleArray(MembraneModes.MAX_MODES)
    private var shapePosition = Double.NaN
    private val presetShapes = DoubleArray(MembraneModes.MAX_MODES)
    private var presetPosition = Double.NaN

    init {
        for (port in listOf(pitch, amplitude, hardness, position, attack)) addPort(port)
        for (port in listOf(strike, click, frequency)) addPort(port)
        // This takes a few msec, so do it now instead of when the first note is played.
        updateShapes(shapes, 0.0)
        StickAttack.get(frameRate)
    }

    /** @param velocity from 0.0 to 1.0 */
    fun strike(velocity: Double, newStroke: DrumStroke) {
        strikeVelocity = (velocity * newStroke.velocityScale).coerceAtMost(1.0)
        stroke = newStroke
        // The ports will be up to date when this unit generates.
        isStrikePending = true
    }

    /** Stop the stick. */
    fun clear() {
        pulse.clear()
        clickFilter1.clear()
        clickFilter2.clear()
        clickPosition = clickTable.size
    }

    override fun generate() {
        val currentFrequency = AudioMath.pitchToFrequency(pitch.getValues()[0].toDouble())
        frequency.getValues().fill(currentFrequency.toFloat())
        if (isStrikePending) {
            isStrikePending = false
            startStrike(currentFrequency)
        }

        val strikes = strike.getValues()
        if (pulse.isActive) {
            for (i in strikes.indices) strikes[i] = pulse.next()
        } else {
            strikes.fill(0.0f)
        }
        playClick()
    }

    private fun playClick() {
        val clicks = click.getValues()
        if (clickPosition >= clickTable.size) {
            clicks.fill(0.0f)
            return
        }
        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            val x = if (clickPosition < clickTable.size) clickTable[clickPosition++] else 0.0f
            clicks[i] = clickFilter2.process(clickFilter1.process(clickGain * x))
            clickGain *= clickDecay
        }
    }

    private fun updateShapes(target: DoubleArray, position: Double) {
        for (i in target.indices) target[i] = MembraneModes.shapeAt(i, position)
    }

    private fun startStrike(frequency: Double) {
        val drum = preset
        val currentPosition = max(position.getValues()[0].toDouble(), stroke.minPosition).coerceIn(0.0, MAX_POSITION)
        val handDecay = if (stroke == DrumStroke.SLAP && !drum.isHandDrum) DrumStroke.NO_HAND else stroke.handDecay
        if (currentPosition != shapePosition) {
            shapePosition = currentPosition
            updateShapes(shapes, currentPosition)
        }
        if (drum.position != presetPosition) {
            presetPosition = drum.position
            updateShapes(presetShapes, drum.position)
        }

        val currentHardness = (hardness.getValues()[0] + stroke.extraHardness).coerceAtMost(1.0)
        val contact = contactTime(currentHardness, strikeVelocity)
        val presetContact = contactTime(drum.hardness, REFERENCE_VELOCITY)

        // A hit near the center only moves a few of the upper modes. They are too far apart to hide each other,
        // so they would squeak if they were louder than normal.
        // A hit near the edge moves all of them.
        val maxHighBoost = when {
            currentPosition >= drum.position -> drum.maxEdgeBoost
            drum.hasDullCenter -> 1.0
            else -> DrumPreset.NO_LIMIT
        }

        // The levels in the preset are what you hear for a normal hit at the normal position.
        // So work backwards to find how loud each mode is when it moves.
        var energy = 0.0
        var normalEnergy = 0.0 // for the same hit at the normal position
        var presetEnergy = 0.0
        var presetPower = 0.0
        modes.size = drum.numModes
        for (i in 0 until drum.numModes) {
            val ratio = drum.ratioAt(i)
            val omega = 2.0 * PI * frequency * ratio / frameRate
            val presetShape = max(MIN_SHAPE, abs(presetShapes[i]))
            var inputGain = shapes[i]
            if (ratio > MIN_HIGH_RATIO) {
                val limit = maxHighBoost * presetShape
                inputGain = inputGain.coerceIn(-limit, limit)
            }
            val motion = presetShape * max(MIN_PULSE_GAIN, MalletPulse.gainAt(omega, presetContact, frameRate))
            val level = drum.levelAt(i)
            // If neighboring modes push the air in opposite directions then the sound starts gently.
            // If they all push the same way then they add up to a sharp spike.
            val sign = if (drum.hasSharpStart || i % 2 == 0) 1.0 else -1.0
            // The hand and the drum both take energy from the mode.
            val decay = if (handDecay == DrumStroke.NO_HAND) {
                drum.decayAt(i)
            } else {
                1.0 / ((1.0 / drum.decayAt(i)) + (1.0 / handDecay))
            }
            modes.set(i, ratio, decay, inputGain, sign * level / motion)

            val pulseGain = MalletPulse.gainAt(omega, contact, frameRate)
            energy += (inputGain * pulseGain).pow(2)
            normalEnergy += (presetShape * pulseGain).pow(2)
            presetEnergy += motion * motion
            presetPower += level * level
        }
        val loudness = sqrt(presetEnergy / presetPower) * LEVEL * drum.gain
        for (i in 0 until modes.size) modes.outputGains[i] *= loudness
        modes.notifyChanged()

        // The head hardly moves near the edge, so do not hit it much harder to make up for that.
        if (currentPosition >= drum.position) energy = max(energy, normalEnergy / drum.maxEdgeBoost.pow(2))

        // The energy of the head will be 1.0 for the hardest hit, wherever the drum is hit.
        val strength = strikeVelocity.pow(LOUDNESS_POWER) * amplitude.getValues()[0]
        pulse.strike(strength / sqrt(energy), contact, frameRate)

        clickTable = StickAttack.get(frameRate).table
        clickPosition = 0
        val clickLevel = attack.getValues()[0] + stroke.extraAttack
        clickGain = (CLICK_LEVEL * drum.gain * strength * clickLevel).toFloat()
        clickDecay = 10.0.pow(-3.0 / (drum.attackDecay * frameRate)).toFloat()
        val octaves = (CLICK_VELOCITY_OCTAVES * (strikeVelocity - REFERENCE_VELOCITY)) +
                (CLICK_HARDNESS_OCTAVES * (currentHardness - 0.5))
        clickFilter1.setCutoff((CLICK_CUTOFF * 2.0.pow(octaves)).coerceAtMost(0.4 * frameRate), frameRate)
        clickFilter2.pole = clickFilter1.pole
    }

    companion object {
        /** The velocity that the presets were designed for. */
        const val REFERENCE_VELOCITY = 0.8

        /** The edge cannot move, so the stick has to hit inside it. */
        private const val MAX_POSITION = 0.95

        // Prevent a mode that is hardly moved by a normal hit from being too loud for other hits.
        private const val MIN_SHAPE = 0.3
        private const val MIN_PULSE_GAIN = 0.03

        /** Modes above this ratio are limited when the drum is hit in an unusual place. */
        private const val MIN_HIGH_RATIO = 4.5

        /** Time until the peak of the pulse in seconds, for the softest and hardest sticks. */
        private const val SOFT_CONTACT = 0.0025
        private const val HARD_CONTACT = 0.0001

        /** A stick bounces off faster when it hits harder. */
        private const val CONTACT_VELOCITY_POWER = -0.5

        private const val LOUDNESS_POWER = 1.4
        private const val LEVEL = 0.25
        private const val CLICK_LEVEL = 0.3
        private const val CLICK_CUTOFF = 3000.0
        private const val CLICK_VELOCITY_OCTAVES = 3.0
        private const val CLICK_HARDNESS_OCTAVES = 3.0

        fun contactTime(hardness: Double, velocity: Double): Double =
            SOFT_CONTACT * (HARD_CONTACT / SOFT_CONTACT).pow(hardness) *
                    (max(0.05, velocity) / REFERENCE_VELOCITY).pow(CONTACT_VELOCITY_POWER)
    }
}

/**
 * A way of hitting a drum. The settings are combined with the ports.
 *
 * @property minPosition the hit is at least this far from the center
 * @property extraAttack added to the level of the click
 * @property handDecay time in seconds for a hand resting on the head to stop it, if nothing else did
 */
internal enum class DrumStroke(
    val velocityScale: Double = 1.0,
    val extraHardness: Double = 0.0,
    val minPosition: Double = 0.0,
    val extraAttack: Double = 0.0,
    val handDecay: Double = NO_HAND,
) {
    NORMAL,
    ACCENT(velocityScale = 1.3),

    /** One hand rests on the head. */
    MUTE(handDecay = 0.2),

    /**
     * A sharp slap near the edge that leaves the hand on the head. With a stick it is a rim shot, which rings.
     * The attack is loud, so the velocity is reduced to prevent clipping.
     */
    SLAP(velocityScale = 0.85, extraHardness = 0.25, minPosition = 0.75, extraAttack = 0.5, handDecay = 0.14),
    ;

    companion object {
        const val NO_HAND = 0.0
    }
}

/**
 * Describes one kind of drum.
 *
 * The lowest partials are listed because the air, the shell and the second head move them away from the
 * frequencies of an ideal membrane. The upper ones are too close together to hear one at a time,
 * so they continue from the last one in the list, with the same spacing as an ideal membrane.
 *
 * @property numModes total number of modes, including the ones that are not in the list
 * @property upperLevel in dB of the first mode after the list
 * @property upperSlope change in level in dB for each octave above that
 * @property upperDecay in seconds for the first mode after the list. Higher ones are shorter.
 * @property position where the drum is normally hit, from 0.0 in the center to 1.0 at the edge
 * @property attack level of the click of the stick, from 0.0 to 1.0
 * @property attackDecay time in seconds for the click to decay by an extra 60 dB
 * @property glide in semitones for the hardest hit
 * @property hasDullCenter true if hitting nearer the center does not make the high modes any louder
 * @property maxEdgeBoost limits how much stronger the high modes and the hit can be nearer the edge.
 *     1.0 is no stronger.
 * @property hasSharpStart true if all the modes push the air the same way at first, which makes a spike
 * @property gain makes the drums sound about equally loud
 * @property isHandDrum true if it is played with the hands instead of sticks
 */
internal class DrumPreset(
    val name: String,
    private val partials: List<Partial>,
    val numModes: Int,
    private val upperLevel: Double,
    private val upperSlope: Double,
    private val upperDecay: Double,
    val hardness: Double,
    val position: Double,
    val attack: Double,
    val attackDecay: Double,
    val glide: Double,
    val hasDullCenter: Boolean,
    val maxEdgeBoost: Double = NO_LIMIT,
    val hasSharpStart: Boolean = false,
    val gain: Double = 1.0,
    val isHandDrum: Boolean = false,
) {
    /**
     * @property ratio frequency relative to the pitch of the note
     * @property level in dB
     * @property decay time in seconds to decay by 60 dB
     */
    class Partial(val ratio: Double, val level: Double, val decay: Double)

    init {
        require(partials.isNotEmpty() && partials.size <= numModes && numModes <= MembraneModes.MAX_MODES)
    }

    private val ratios = DoubleArray(numModes) { i ->
        if (i < partials.size) partials[i].ratio else partials.last().ratio * stretchAt(i)
    }
    private val levels = DoubleArray(numModes) { i ->
        val decibels = if (i < partials.size) partials[i].level else upperLevel + (upperSlope * log2(stretchAt(i)))
        10.0.pow(decibels / 20.0)
    }
    private val decays = DoubleArray(numModes) { i ->
        if (i < partials.size) partials[i].decay else upperDecay / sqrt(stretchAt(i))
    }

    /** @return frequency of a mode relative to the last one in the list */
    private fun stretchAt(index: Int): Double =
        MembraneModes.ratioAt(index) / MembraneModes.ratioAt(partials.size - 1)

    fun ratioAt(index: Int): Double = ratios[index]
    fun levelAt(index: Int): Double = levels[index]
    fun decayAt(index: Int): Double = decays[index]

    companion object {
        const val NO_LIMIT = 1000.0

        // These were chosen by measuring recordings of drums.
        private val KICK = DrumPreset(
            name = "Kick",
            partials = listOf(
                Partial(1.00, 0.0, 0.80),
                Partial(1.45, -16.0, 0.40),
                Partial(2.00, -19.0, 0.60),
                Partial(2.30, -9.0, 0.49),
                Partial(2.95, -18.0, 0.55),
                Partial(3.30, -9.0, 0.27),
                Partial(3.90, -24.0, 0.40),
                Partial(4.25, -28.0, 0.40),
                Partial(4.85, -31.0, 0.40),
                Partial(5.85, -36.0, 0.50),
                Partial(7.00, -31.0, 0.33),
                Partial(7.40, -32.0, 0.38),
                Partial(8.70, -35.0, 0.40),
            ),
            numModes = 32, upperLevel = -35.0, upperSlope = -6.0, upperDecay = 0.35,
            hardness = 0.35, position = 0.3, attack = 0.15, attackDecay = 0.1, glide = 6.0,
            hasDullCenter = true, hasSharpStart = true, gain = 1.5,
        )

        /** Small toms do not ring for as long and are hit with the same sticks, so they sound brighter. */
        private fun createTom(name: String, decayScale: Double, hardness: Double, glide: Double) = DrumPreset(
            name = name,
            partials = listOf(
                Partial(1.000, 0.0, 1.66 * decayScale),
                Partial(1.729, -17.7, 1.93 * decayScale),
                Partial(1.917, -10.6, 0.69 * decayScale),
                Partial(2.292, -31.6, 1.14 * decayScale),
                Partial(2.646, -11.8, 0.63 * decayScale),
                Partial(3.042, -27.0, 2.00 * decayScale),
                Partial(3.354, -19.0, 1.29 * decayScale),
                Partial(3.646, -28.9, 1.24 * decayScale),
                Partial(4.062, -24.2, 0.97 * decayScale),
                Partial(4.292, -22.0, 0.72 * decayScale),
                Partial(4.688, -29.6, 2.00 * decayScale),
                Partial(4.979, -25.5, 1.66 * decayScale),
                Partial(5.875, -28.0, 0.75 * decayScale),
            ),
            numModes = 56, upperLevel = -28.0, upperSlope = -7.0, upperDecay = 0.65 * decayScale,
            hardness = hardness, position = 0.4, attack = 0.5, attackDecay = 2.0, glide = glide,
            hasDullCenter = true,
        )

        private val CONGA = DrumPreset(
            name = "Conga",
            partials = listOf(
                Partial(0.311, -28.0, 0.42), // the air inside the drum
                Partial(1.000, 0.0, 0.74),
                Partial(1.290, -10.0, 0.31),
                Partial(1.710, -19.0, 0.77),
                Partial(2.340, -32.0, 0.50),
                Partial(2.570, -18.0, 0.27),
                Partial(3.400, -26.0, 0.27),
            ),
            numModes = 28, upperLevel = -26.0, upperSlope = -10.0, upperDecay = 0.22,
            hardness = 0.25, position = 0.6, attack = 0.25, attackDecay = 0.05, glide = 0.1,
            hasDullCenter = false, isHandDrum = true,
        )

        /** The low partials ring for a long time. Two close ones beat slowly, which makes it sound round. */
        private val LOW_TIMBALE = DrumPreset(
            name = "LowTimbale",
            partials = listOf(
                Partial(1.000, -3.0, 0.95),
                Partial(1.985, -9.0, 2.30),
                Partial(2.006, -12.0, 2.10),
                Partial(2.220, -11.0, 0.50),
                Partial(2.235, -27.0, 2.30),
                Partial(2.950, -24.0, 2.80),
                Partial(3.070, -14.0, 0.25),
                Partial(3.080, -29.0, 2.40),
                Partial(4.050, -8.0, 1.10),
                Partial(4.480, -24.0, 0.30),
                Partial(5.030, -15.0, 1.50),
                Partial(5.260, -17.0, 1.40),
                Partial(6.200, -23.0, 0.30),
                Partial(7.130, -20.0, 0.75),
                Partial(7.530, -31.0, 1.60),
                Partial(8.180, -22.0, 0.95),
                Partial(8.370, -18.0, 0.50),
                Partial(10.170, -28.0, 1.10),
                Partial(11.600, -23.0, 0.65),
                Partial(12.250, -26.0, 0.75),
            ),
            numModes = 64, upperLevel = -25.0, upperSlope = -2.0, upperDecay = 0.50,
            hardness = 0.6, position = 0.5, attack = 0.7, attackDecay = 1.0, glide = 2.0,
            hasDullCenter = true, maxEdgeBoost = 1.4, hasSharpStart = true, gain = 0.8,
        )

        /** The metal shell of a timbale adds many strong high partials. */
        private val HIGH_TIMBALE = DrumPreset(
            name = "HighTimbale",
            partials = listOf(
                Partial(1.00, -3.0, 0.75),
                Partial(1.98, -4.0, 0.85),
                Partial(2.21, -10.0, 0.64),
                Partial(2.95, -16.0, 1.00),
                Partial(3.80, -21.0, 0.90),
                Partial(4.00, -11.0, 1.00),
                Partial(4.42, -8.0, 0.25),
                Partial(4.90, -15.0, 1.20),
                Partial(5.10, -8.0, 0.40),
                Partial(5.30, -13.0, 0.70),
                Partial(6.10, -15.0, 0.56),
                Partial(6.40, -16.0, 0.60),
                Partial(7.00, -20.0, 0.90),
                Partial(7.40, -21.0, 0.80),
                Partial(8.00, -19.0, 0.72),
                Partial(8.30, -17.0, 0.56),
                Partial(8.75, -21.0, 0.75),
                Partial(9.30, -25.0, 0.90),
                Partial(9.90, -26.0, 0.90),
                Partial(10.90, -21.0, 0.40),
            ),
            numModes = 64, upperLevel = -22.0, upperSlope = -2.0, upperDecay = 0.50,
            hardness = 0.7, position = 0.5, attack = 0.7, attackDecay = 1.0, glide = 1.5,
            hasDullCenter = true, maxEdgeBoost = 1.4, hasSharpStart = true, gain = 0.8,
        )

        val ALL = listOf(
            KICK,
            createTom("LowTom", decayScale = 1.25, hardness = 0.45, glide = 3.5),
            createTom("MidTom", decayScale = 1.0, hardness = 0.5, glide = 3.5),
            createTom("HighTom", decayScale = 0.75, hardness = 0.55, glide = 3.0),
            CONGA,
            LOW_TIMBALE,
            HIGH_TIMBALE,
        )
    }
}
