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
import com.softsynth.ksyn.dsp.BiquadLowPass
import com.softsynth.ksyn.dsp.FractionalDelay
import com.softsynth.ksyn.dsp.LagrangeFractionalDelay
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.util.PseudoRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Physical model of a bowed string using a 1D digital waveguide.
 *
 * The string is split at [bowPosition] into two fractional delay lines:
 * one running from the bow to the nut (`nutDelay`) and one from the bow to the bridge (`bridgeDelay`).
 * At each sample, a nonlinear stick-slip friction curve couples [bowVelocity] and [bowPressure]
 * to the incoming velocity waves, producing self-sustained Helmholtz motion.
 *
 * Because the same waveguide holds the string's energy:
 * - Changing [frequency] while bowing produces smooth legato and vibrato.
 * - Setting [bowVelocity] to 0 while keeping [bowPressure] > 0 damps the string (staccato stop).
 * - Setting [bowPressure] to 0 lifts the bow off so the string rings out freely according to [decay].
 * - Driving [input] with a burst plucks the string (pizzicato), optionally pre-damped with [fingerDamping].
 *
 * @param minFrequency lowest frequency supported, determines the size of the delay lines
 */
class BowedString(
    val minFrequency: Double = DEFAULT_MIN_FREQUENCY,
) : UnitFilter(), SupportsAutoDisable {

    /** Fundamental frequency in Hz. */
    val frequency = UnitInputPort("Frequency", 220.0)

    /**
     * Signed bow velocity from -1.0 (up-bow) to +1.0 (down-bow).
     * 0.0 means the bow is stationary on the string (damping it if [bowPressure] > 0).
     */
    val bowVelocity = UnitInputPort("BowVelocity", 0.0)

    /**
     * Normalized bow force against the string, 0.0 to 1.0.
     * 0.0 lifts the bow off the string so it rings freely.
     */
    val bowPressure = UnitInputPort("BowPressure", 0.0)

    /**
     * Where the bow touches the string as a fraction of its length from the bridge.
     * Small values (0.05) sound bright/glassy (sul ponticello); larger values (0.35) sound hollow (sul tasto).
     */
    val bowPosition = UnitInputPort("BowPosition", 0.14)

    /**
     * Finger or plectrum damping applied at the string junction, 0.0 to 1.0.
     * Raise briefly before plucking to mute residual vibration cleanly.
     */
    val fingerDamping = UnitInputPort("FingerDamping", 0.0)

    /** Time in seconds for the free string (when [bowPressure] is 0) to decay by 60 dB. */
    val decay = UnitInputPort("Decay", 3.0)

    /**
     * Brightness of the bridge reflection filter, 0.0 (dark) to 1.0 (bright).
     * Sets the low-pass cutoff relative to the fundamental.
     */
    val brightness = UnitInputPort("Brightness", 0.5)

    private val nutDelay: LagrangeFractionalDelay
    private val bridgeDelay: LagrangeFractionalDelay
    private val bridgeFilter = BiquadLowPass()
    private val rosinNoise = PseudoRandom()

    private var loopGain = 0.0f
    private var filterDelay = 0.0
    private var denormalOffset = DENORMAL_OFFSET

    private var lowestFrequency = minFrequency
    private var highestFrequency = 1000.0

    // Parameters cached per block to avoid recalculating filter coefficients unnecessarily.
    private var blockFrequency = -1.0
    private var blockDecay = -1.0
    private var blockBrightness = -1.0

    private var autoDisableTarget: UnitGenerator? = null
    private var autoDisableEnabled = false

    override val isAutoDisableEnabled: Boolean
        get() = autoDisableEnabled

    /** The unit is disabled when the string stays below this level. Default is -90 dB. */
    var autoDisableThreshold = 3.0e-5f

    /** Minimum time in seconds that the string must be quiet before it is disabled. */
    var autoDisableQuietTime = 0.01
    private var quietFrames = 0

    /** Approximate peak level of the waves on the string. It falls slowly enough to span a low note's period. */
    internal var level = 0.0f
        private set

    init {
        val maxDelay = ceil(MAX_FRAME_RATE / minFrequency).toInt()
        nutDelay = LagrangeFractionalDelay(maxDelay)
        bridgeDelay = LagrangeFractionalDelay(maxDelay)

        addPort(frequency)
        addPort(bowVelocity)
        addPort(bowPressure)
        addPort(bowPosition)
        addPort(fingerDamping)
        addPort(decay)
        addPort(brightness)

        frequency.setup(minFrequency, 220.0, 2000.0)
        bowVelocity.setup(-1.0, 0.0, 1.0)
        bowPressure.setup(0.0, 0.0, MAX_BOW_PRESSURE.toDouble())
        bowPosition.setup(MIN_BOW_POSITION, 0.14, MAX_BOW_POSITION)
        fingerDamping.setup(0.0, 0.0, 1.0)
        decay.setup(0.01, 3.0, 30.0)
        brightness.setup(0.0, 0.5, 1.0)
    }

    override fun generate() {
        val frameRateLocal = frameRate
        val inputs = input.getValues()
        val outputs = output.getValues()
        val frequencies = frequency.getValues()
        val bowVelocities = bowVelocity.getValues()
        val bowPressures = bowPressure.getValues()
        val bowPositions = bowPosition.getValues()
        val fingerDampings = fingerDamping.getValues()

        updateBlockParameters(frequencies[0].toDouble(), frameRateLocal)

        denormalOffset = -denormalOffset
        var peak = 0.0f
        var activelyBowing = false

        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            val f = frequencies[i].toDouble().coerceIn(lowestFrequency, highestFrequency)
            val totalStringDelay = ((frameRateLocal / f) - filterDelay)
                .coerceAtLeast(2.0 * FractionalDelay.MIN_DELAY)

            val pos = bowPositions[i].toDouble().coerceIn(MIN_BOW_POSITION, MAX_BOW_POSITION)
            val bridgeTarget = (pos * totalStringDelay)
                .coerceIn(FractionalDelay.MIN_DELAY, totalStringDelay - FractionalDelay.MIN_DELAY)
            val nutTarget = totalStringDelay - bridgeTarget

            bridgeDelay.setDelay(bridgeTarget, 0.0)
            nutDelay.setDelay(nutTarget, 0.0)

            // Rigid nut reflects velocity waves with inversion (-1).
            val fromNut = -nutDelay.read()
            // Bridge reflects with inversion, low-pass filtering, and loop decay loss.
            val bridgeFiltered = bridgeFilter.process(bridgeDelay.read())
            val fromBridge = -loopGain * bridgeFiltered

            // Incoming string velocity at the bow junction.
            val vIn = fromNut + fromBridge
            val vBow = bowVelocities[i].coerceIn(-1.0f, 1.0f) * MAX_BOW_VELOCITY
            val pressure = bowPressures[i].coerceIn(0.0f, MAX_BOW_PRESSURE)

            val stickiness = bowStickFactor(vBow, vBow - vIn, pressure)
            val rosinGrit = if (pressure > 0.0f && abs(vBow) > 1.0e-4f) {
                activelyBowing = true
                (rosinNoise.nextRandomDouble().toFloat()) * ROSIN_NOISE_LEVEL * pressure * abs(vBow)
            } else {
                0.0f
            }
            val deltaV = (stickiness * (vBow - vIn)) + rosinGrit

            // Optional finger damping attenuates waves passing the junction.
            val damp = 1.0f - (MAX_FINGER_DAMP_PER_PASS * fingerDampings[i].coerceIn(0.0f, 1.0f))
            val excitation = inputs[i]

            val toNut = ((fromBridge + deltaV) * damp) + excitation + denormalOffset
            val toBridge = ((fromNut + deltaV) * damp) + excitation - denormalOffset

            nutDelay.write(toNut)
            bridgeDelay.write(toBridge)

            outputs[i] = bridgeFiltered * OUTPUT_GAIN
            peak = max(peak, max(abs(toNut), max(abs(toBridge), abs(excitation))))
        }

        level = max(peak, level * LEVEL_DECAY_PER_BLOCK)

        if (autoDisableEnabled) {
            if (activelyBowing) {
                quietFrames = 0
            } else {
                checkAutoDisable(peak)
            }
        }
    }

    /**
     * Nonlinear stick-slip friction factor in [0.0, 0.98].
     *
     * The breakaway threshold scales with both [pressure] and the bow speed magnitude so that
     * slow and fast bow strokes stay inside the playable Helmholtz regime across a wide XY range,
     * while very light pressure sounds airy (flautando) and very heavy pressure adds crunch.
     * At zero [pressure], returns 0.0 so the bow exerts no force on the string.
     */
    private fun bowStickFactor(vBow: Float, vDiff: Float, pressure: Float): Float {
        if (pressure <= 0.0f) return 0.0f
        val maxStick = MAX_STICK * min(1.0f, pressure * PRESSURE_CONTACT_SLOPE)
        val staticThreshold = STATIC_SLIP_SCALE * pressure
        val bowThreshold = abs(vBow) * (BASE_SLIP_RATIO + (PRESSURE_SLIP_RATIO * pressure))
        val slipThreshold = max(staticThreshold, bowThreshold)
        val ratio = abs(vDiff) / slipThreshold
        val r2 = ratio * ratio
        return maxStick / (1.0f + (r2 * r2))
    }

    private fun updateBlockParameters(rawFrequency: Double, frameRateLocal: Double) {
        lowestFrequency = max(minFrequency, frameRateLocal / nutDelay.maxDelay)
        highestFrequency = frameRateLocal / MIN_PERIOD
        val currentFrequency = rawFrequency.coerceIn(lowestFrequency, highestFrequency)
        val currentDecay = decay.getValues()[0].toDouble()
        val currentBrightness = brightness.getValues()[0].toDouble()
        val omega = 2.0 * PI * currentFrequency / frameRateLocal

        val filterChanged = (currentFrequency != blockFrequency) || (currentBrightness != blockBrightness)
        if (filterChanged) {
            val ratio = MIN_CUTOFF_RATIO * (MAX_CUTOFF_RATIO / MIN_CUTOFF_RATIO)
                .pow(currentBrightness.coerceIn(0.0, 1.0))
            bridgeFilter.setCutoff(currentFrequency * ratio, frameRateLocal)
            filterDelay = bridgeFilter.phaseDelayAt(omega)
        }
        if (filterChanged || currentDecay != blockDecay) {
            loopGain = if (currentDecay <= 0.0) {
                0.0f
            } else {
                val loss = 10.0.pow(-3.0 / (currentDecay * currentFrequency))
                min(MAX_LOOP_GAIN, loss / bridgeFilter.gainAt(omega)).toFloat()
            }
        }
        blockFrequency = currentFrequency
        blockDecay = currentDecay
        blockBrightness = currentBrightness
    }

    private fun checkAutoDisable(peak: Float) {
        if (peak < autoDisableThreshold) {
            quietFrames += Synthesizer.FRAMES_PER_BLOCK
            val period = frameRate / max(blockFrequency, lowestFrequency)
            val framesNeeded = max(period, autoDisableQuietTime * frameRate)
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

    /** Silence the string by clearing both delay lines and the bridge filter. */
    fun clear() {
        nutDelay.clear()
        bridgeDelay.clear()
        bridgeFilter.clear()
        quietFrames = 0
        level = 0.0f
    }

    companion object {
        const val DEFAULT_MIN_FREQUENCY = 40.0
        const val MAX_FRAME_RATE = 96000.0
        const val MIN_PERIOD = 6.0

        private const val MIN_BOW_POSITION = 0.04
        private const val MAX_BOW_POSITION = 0.50

        private const val MIN_CUTOFF_RATIO = 2.0
        private const val MAX_CUTOFF_RATIO = 32.0

        private const val MAX_BOW_VELOCITY = 0.20f
        private const val MAX_BOW_PRESSURE = 3.0f
        private const val OUTPUT_GAIN = 1.75f
        private const val MAX_STICK = 0.98f
        private const val PRESSURE_CONTACT_SLOPE = 8.0f
        private const val STATIC_SLIP_SCALE = 0.22f
        private const val BASE_SLIP_RATIO = 0.85f
        private const val PRESSURE_SLIP_RATIO = 0.70f
        private const val ROSIN_NOISE_LEVEL = 0.005f
        private const val MAX_FINGER_DAMP_PER_PASS = 0.5f

        private const val DENORMAL_OFFSET = 1.0e-18f
        private const val LEVEL_DECAY_PER_BLOCK = 0.99f
        private const val MAX_LOOP_GAIN = 0.99999
    }
}
