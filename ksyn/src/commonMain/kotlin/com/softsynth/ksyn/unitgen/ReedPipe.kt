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

package com.softsynth.ksyn.unitgen

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.dsp.FractionalDelay
import com.softsynth.ksyn.dsp.LagrangeFractionalDelay
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.util.PseudoRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Physical model of a reed instrument, such as a clarinet, saxophone, oboe or bassoon,
 * using a 1D digital waveguide.
 *
 * The reed is a valve that is pushed shut by [breathPressure] and pushed open by the pressure in the bore.
 * It is modeled as a reflection whose strength depends on the difference between those pressures.
 * Pressure waves travel down the bore, reflect from the open end, and return to move the reed,
 * which sustains the oscillation when the breath is strong enough.
 *
 * The bore is modeled as a loop that is split by the reed into two fractional delay lines.
 * The position of the reed in the loop determines the shape of the bore, see [conicity].
 * The same model is used for single and double reeds. A double reed has a higher [reedStiffness].
 *
 * The oscillation starts when [breathPressure] is above about 0.5.
 * Changing [frequency] while blowing produces a legato slur.
 * Setting [breathPressure] to 0 lets the vibration in the bore die away.
 *
 * @param minFrequency lowest frequency supported, determines the size of the delay lines
 * @param maxFrameRate highest frame rate at which [minFrequency] can be played.
 *     At higher rates the lowest frequency is limited by the size of the delay lines.
 */
class ReedPipe(
    val minFrequency: Double = DEFAULT_MIN_FREQUENCY,
    maxFrameRate: Double = DEFAULT_MAX_FRAME_RATE,
) : UnitFilter(), SupportsAutoDisable {

    /** Fundamental frequency in Hz. Updated once per block. */
    val frequency = UnitInputPort("Frequency", 220.0)

    /**
     * Pressure of the breath in the mouth, 0.0 to 0.95.
     * The reed is silent below about 0.5, except for the noise. It is reliable from 0.6 to 0.95.
     * The pressure at the [input] port is added to this.
     */
    val breathPressure = UnitInputPort("BreathPressure", 0.0)

    /**
     * Shape of the bore. Updated once per block.
     *
     * 0.0 is a cylinder like a clarinet, which has mostly odd harmonics.
     * 1.0 is a cone like a saxophone, oboe or bassoon, which has all of the harmonics.
     *
     * A bright cone may jump up an octave on notes below about 65 Hz. Use 0.9 for low instruments.
     */
    val conicity = UnitInputPort("Conicity", 0.0)

    /**
     * How quickly the reed closes as the pressure difference increases.
     * A higher stiffness speaks at a lower [breathPressure], but may choke when blown hard.
     */
    val reedStiffness = UnitInputPort("ReedStiffness", 0.6)

    /**
     * Brightness of the reflection from the open end of the bore, 0.0 (dark) to 1.0 (bright).
     * Sets the low-pass cutoff relative to the fundamental. Updated once per block.
     */
    val brightness = UnitInputPort("Brightness", 0.5)

    /** Turbulence of the air passing the reed, as a fraction of [breathPressure]. */
    val breathNoise = UnitInputPort("BreathNoise", 0.03)

    // The two parts of the loop on either side of the reed.
    private val longDelay: LagrangeFractionalDelay
    private val shortDelay: LagrangeFractionalDelay
    private val maxLoopFrames = maxFrameRate / minFrequency
    private val boreFilter = OnePoleLowPass()
    internal val turbulence = PseudoRandom() // internal so that tests can set the seed

    // Tracks the DC offset in the loop so that it can be removed.
    private var steadyPressure = 0.0f
    private var steadyCoefficient = 0.0f

    // Pulse that starts the note in the right register. It is finished when the phase reaches 1.0.
    private var isOnsetArmed = true
    private var onsetPhase = 1.0
    private var onsetIncrement = 0.0

    // Fades out the previous note when the breath stops. Otherwise it could disturb the start of the next note.
    private var isDamping = false
    private var boreGain = 1.0f

    // Keep the old tuning until the previous note has been cleared from the bore.
    private var isTuningHeld = false

    // The bore is dark when this is below 0.0, then becomes bright, and is finished at 1.0.
    // It starts to increase when the vibration becomes strong.
    private var openness = 1.0
    private var isStrong = false

    // The bell radiates high frequencies better than low ones. This also removes the DC from the breath.
    private var bellPole = 0.0f
    private var bellGain = 1.0f
    private var bellX1 = 0.0f
    private var bellY1 = 0.0f

    private var denormalOffset = DENORMAL_OFFSET

    // Parameters cached per block to avoid recalculating coefficients unnecessarily.
    private var blockFrequency = -1.0
    private var blockConicity = -1.0
    private var blockBrightness = -1.0
    private var blockFrameRate = -1.0

    private var autoDisableTarget: UnitGenerator? = null
    private var autoDisableEnabled = false

    override val isAutoDisableEnabled: Boolean
        get() = autoDisableEnabled

    /** The unit is disabled when the pressure stays below this level. Default is -90 dB. */
    var autoDisableThreshold = 3.0e-5f

    /** Minimum time in seconds that the pipe must be quiet before it is disabled. */
    var autoDisableQuietTime = 0.01
    private var quietFrames = 0

    init {
        longDelay = LagrangeFractionalDelay(ceil(maxLoopFrames * (1.0 - CONE_REED_POSITION)).toInt())
        shortDelay = LagrangeFractionalDelay(ceil(maxLoopFrames * CYLINDER_REED_POSITION).toInt())

        addPort(frequency)
        addPort(breathPressure)
        addPort(conicity)
        addPort(reedStiffness)
        addPort(brightness)
        addPort(breathNoise)

        frequency.setup(minFrequency, 220.0, 2000.0)
        breathPressure.setup(0.0, 0.0, MAX_BREATH_PRESSURE.toDouble())
        conicity.setup(0.0, 0.0, 1.0)
        reedStiffness.setup(MIN_STIFFNESS.toDouble(), 0.6, MAX_STIFFNESS.toDouble())
        brightness.setup(0.0, 0.5, 1.0)
        breathNoise.setup(0.0, 0.03, 1.0)
    }

    override fun generate() {
        val inputs = input.getValues()
        val outputs = output.getValues()
        val breathPressures = breathPressure.getValues()
        val stiffnesses = reedStiffness.getValues()
        val breathNoises = breathNoise.getValues()

        checkOnset(breathPressures[0])
        updateBlockParameters()

        denormalOffset = -denormalOffset
        val offset = denormalOffset
        var peak = 0.0f
        var borePeak = 0.0f
        // Drain the DC quickly when the breath stops so that low notes can be disabled sooner.
        val drain = if (isOnsetArmed) steadyCoefficient * QUIET_DRAIN_SCALE else steadyCoefficient
        // Fade the bore out when the breath stops, then back in after it has been cleared.
        val targetGain = if (isDamping) 0.0f else 1.0f
        val gainRate = (framePeriod / DAMPING_SECONDS).toFloat()

        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            val noise = turbulence.nextRandomDouble().toFloat() * breathNoises[i]
            val breath = min(max(breathPressures[i], 0.0f), MAX_BREATH_PRESSURE) * (1.0f + noise)
            val push = if (onsetPhase < 1.0) breath + nextOnset() else breath
            val pressure = min(max(push + inputs[i], -MAX_BREATH_PRESSURE), MAX_BREATH_PRESSURE)

            // The open end of the bore reflects with inversion and loses high frequencies.
            boreGain += gainRate * (targetGain - boreGain)
            val fromBell = -LOOP_GAIN * boreGain * boreFilter.process(longDelay.read())
            val borePressure = fromBell - (boreGain * shortDelay.read())

            // The reed reflects completely when it is shut.
            val stiffness = min(max(stiffnesses[i], MIN_STIFFNESS), MAX_STIFFNESS)
            val difference = pressure - borePressure
            val reflection = min(max((1.0f - stiffness) + (stiffness * difference), -1.0f), 1.0f)

            // The steady flow of breath would slowly build up a large DC offset in the loop, so remove it.
            val towardBell = pressure - (difference * reflection) - fromBell
            val vibration = towardBell - steadyPressure
            steadyPressure += drain * vibration

            // Normal playing stays well below the limit. Sucking hard on the reed could otherwise pump up the loop.
            shortDelay.write(fromBell + offset)
            longDelay.write(min(max(vibration, -MAX_BORE_PRESSURE), MAX_BORE_PRESSURE) - offset)

            bellY1 = (bellGain * (borePressure - bellX1)) + (bellPole * bellY1) + offset
            bellX1 = borePressure
            outputs[i] = bellY1 * OUTPUT_GAIN
            peak = max(peak, abs(pressure))
            borePeak = max(borePeak, abs(borePressure))
        }
        peak = max(peak, borePeak)

        if (openness < 1.0 && (isStrong || borePeak > STRONG_PRESSURE)) {
            isStrong = true
            openness += blockFrequency * Synthesizer.FRAMES_PER_BLOCK / (frameRate * OPENING_PERIODS)
        }

        if (autoDisableEnabled) {
            checkAutoDisable(peak)
        }
    }

    /**
     * Ignore changes to the [frequency], [conicity] and [brightness] until the previous note is gone.
     * Suddenly changing the length of the bore while it is still vibrating would make a click.
     *
     * Only call this from a synthesizer command, when the breath is about to be stopped or has already stopped.
     * This does nothing if the bore is already clear.
     */
    internal fun holdTuningUntilClear() {
        isTuningHeld = isDamping || !isOnsetArmed
    }

    private fun updateBlockParameters() {
        if (isTuningHeld) return
        val currentFrequency = frequency.getValues()[0].toDouble()
        val currentConicity = conicity.getValues()[0].toDouble()
        val currentBrightness = brightness.getValues()[0].toDouble()
        val currentFrameRate = frameRate
        if (openness >= 1.0 && currentFrequency == blockFrequency && currentConicity == blockConicity &&
            currentBrightness == blockBrightness && currentFrameRate == blockFrameRate) {
            return
        }
        blockFrequency = currentFrequency
        blockConicity = currentConicity
        blockBrightness = currentBrightness
        blockFrameRate = currentFrameRate

        val lowestFrequency = max(minFrequency, currentFrameRate / maxLoopFrames)
        val limitedFrequency = min(max(currentFrequency, lowestFrequency), currentFrameRate / MIN_PERIOD)

        val brightRatio = MIN_CUTOFF_RATIO * (MAX_CUTOFF_RATIO / MIN_CUTOFF_RATIO)
            .pow(min(max(currentBrightness, 0.0), 1.0))
        val darkRatio = min(brightRatio, ONSET_CUTOFF_RATIO)
        val cutoffRatio = darkRatio + ((brightRatio - darkRatio) * min(max(openness, 0.0), 1.0))
        val cutoff = min(limitedFrequency * cutoffRatio, currentFrameRate * MAX_CUTOFF_FRACTION)
        boreFilter.setCutoff(cutoff, currentFrameRate)

        // The filters are part of the loop so correct for their delay to stay in tune.
        // Removing the DC advances the phase, which is a negative delay.
        val omega = 2.0 * PI * limitedFrequency / currentFrameRate
        onsetIncrement = limitedFrequency / (currentFrameRate * ONSET_CYCLES)
        steadyCoefficient = (omega * STEADY_CUTOFF_RATIO).toFloat()
        val loopFrames = (currentFrameRate / limitedFrequency) - boreFilter.phaseDelayAt(omega) +
                (atan(STEADY_CUTOFF_RATIO) / omega)
        val reedPosition = CYLINDER_REED_POSITION +
                ((CONE_REED_POSITION - CYLINDER_REED_POSITION) * min(max(currentConicity, 0.0), 1.0))
        val shortFrames = max(loopFrames * reedPosition, FractionalDelay.MIN_DELAY)
        shortDelay.setDelay(shortFrames, omega)
        longDelay.setDelay(loopFrames - shortFrames, omega)

        bellPole = exp(-omega * BELL_CUTOFF_RATIO).toFloat()
        bellGain = 0.5f * (1.0f + bellPole)
    }

    /**
     * A weak vibration in a cone can grow faster at the octave than at the fundamental.
     * So when the breath becomes strong enough to play, start with a dark bore that favors the fundamental,
     * and a small pulse at the fundamental. The previous note must be gone by then.
     */
    private fun checkOnset(breath: Float) {
        if (isDamping && (boreGain < DAMPED_LEVEL || breath > ONSET_PRESSURE)) {
            clearBore()
        }
        if (breath < REARM_PRESSURE) {
            if (!isOnsetArmed) {
                isOnsetArmed = true
                isDamping = true
            }
        } else if (isOnsetArmed && breath > ONSET_PRESSURE) {
            isOnsetArmed = false
            onsetPhase = 0.0
            openness = -DARK_PERIODS / OPENING_PERIODS
            isStrong = false
        }
    }

    /** @return a few cycles of a sine wave with a Hann window, which has no DC and no energy at the octave */
    private fun nextOnset(): Float {
        val angle = 2.0 * PI * onsetPhase
        onsetPhase += onsetIncrement
        return (ONSET_LEVEL * 0.5 * (1.0 - cos(angle)) * sin(ONSET_CYCLES * angle)).toFloat()
    }

    private fun checkAutoDisable(peak: Float) {
        if (peak < autoDisableThreshold) {
            quietFrames += Synthesizer.FRAMES_PER_BLOCK
            val framesNeeded = max(maxLoopFrames, autoDisableQuietTime * frameRate)
            if (quietFrames >= framesNeeded) {
                clear()
                (autoDisableTarget ?: this).disableAtEndOfBlock()
            }
        } else {
            quietFrames = 0
        }
    }

    override fun setupAutoDisable(unit: UnitGenerator) {
        autoDisableTarget = unit
        autoDisableEnabled = true
        quietFrames = 0
        unit.isEnabled = false
    }

    override fun setAutoDisableEnabled(enabled: Boolean) {
        val wasEnabled = autoDisableEnabled
        quietFrames = 0
        autoDisableEnabled = enabled
        if (wasEnabled && !enabled) {
            (autoDisableTarget ?: this).isEnabled = true
        }
    }

    /** Silence the pipe by clearing the delay lines and filters. */
    fun clear() {
        clearBore()
        boreGain = 1.0f
        isOnsetArmed = true
        onsetPhase = 1.0
        openness = 1.0
        bellX1 = 0.0f
        bellY1 = 0.0f
        quietFrames = 0
    }

    private fun clearBore() {
        longDelay.clear()
        shortDelay.clear()
        boreFilter.clear()
        steadyPressure = 0.0f
        isDamping = false
        isTuningHeld = false
        // The breath may already be flowing, so let it into the bore gradually.
        boreGain = 0.0f
    }

    companion object {
        const val DEFAULT_MIN_FREQUENCY = 50.0
        const val DEFAULT_MAX_FRAME_RATE = 48000.0

        /** Shortest loop that leaves room for the smallest fractional delay on each side of the reed. */
        private const val MIN_PERIOD = 9.0

        // Position of the reed as a fraction of the loop.
        // Below about 0.30 the pipe tends to jump up an octave.
        private const val CYLINDER_REED_POSITION = 0.50
        private const val CONE_REED_POSITION = 0.31

        private const val MIN_CUTOFF_RATIO = 3.0
        private const val MAX_CUTOFF_RATIO = 12.0
        private const val MAX_CUTOFF_FRACTION = 0.36

        private const val BELL_CUTOFF_RATIO = 2.0

        // The oscillation can only grow above the onset pressure.
        private const val ONSET_PRESSURE = 0.5f
        private const val REARM_PRESSURE = 0.3f

        // Time constant for fading out the previous note, and the level at which it is gone.
        private const val DAMPING_SECONDS = 0.002
        private const val DAMPED_LEVEL = 0.01f

        /** The vibration is well established when it is above this level. */
        private const val STRONG_PRESSURE = 0.4f

        // Chosen by playing thousands of notes with soft and hard attacks.
        // A darker start or a weaker or shorter pulse is slower to speak.
        // A pulse stronger than about 0.5 may jump up an octave.
        // The pulse is negative because a sudden breath is already a positive pulse.
        private const val ONSET_LEVEL = -0.45
        private const val ONSET_CYCLES = 4.0
        private const val ONSET_CUTOFF_RATIO = 4.0

        // Periods of the fundamental to stay dark after the vibration becomes strong, and then to become bright.
        private const val DARK_PERIODS = 4.0
        private const val OPENING_PERIODS = 8.0

        /** Cutoff for removing the DC from the loop, relative to the fundamental. */
        private const val STEADY_CUTOFF_RATIO = 0.02
        private const val QUIET_DRAIN_SCALE = 5.0f

        /** A steady pressure of 1.0 would hold the reed shut so that it could not start to vibrate. */
        private const val MAX_BREATH_PRESSURE = 0.95f
        private const val MAX_BORE_PRESSURE = 2.5f
        private const val MIN_STIFFNESS = 0.3f
        private const val MAX_STIFFNESS = 0.8f
        private const val LOOP_GAIN = 0.98f
        private const val OUTPUT_GAIN = 0.6f

        private const val DENORMAL_OFFSET = 1.0e-18f
    }
}
