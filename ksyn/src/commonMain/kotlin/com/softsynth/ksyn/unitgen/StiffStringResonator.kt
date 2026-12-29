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

import com.softsynth.ksyn.dsp.BridgeFilter
import com.softsynth.ksyn.dsp.DispersionFilter
import com.softsynth.ksyn.dsp.FractionalDelay
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.ports.UnitInputPort
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * String resonator for a stiff string, such as a piano string.
 *
 * This is a [FilterComb] with two filters in the loop.
 * A [DispersionFilter] makes the upper partials sharp, and a one-pole low pass filter
 * makes them decay faster than the fundamental. There can also be a [BridgeFilter].
 *
 * Use it for strings whose pitch is fixed during a note. Small pitch bends are OK.
 *
 * @param minFrequency lowest frequency supported, determines the size of the delay line
 * @param bridgePosition if this is more than zero then a [BridgeFilter] makes the partials uneven.
 *     It is the length of the echo as a fraction of the period, less than 0.5.
 *     Two strings with different positions will beat in a complex way.
 */
class StiffStringResonator(
    minFrequency: Double = DEFAULT_MIN_FREQUENCY,
    private val bridgePosition: Double = 0.0,
) : FilterComb(minFrequency, Interpolation.ALL_PASS) {

    /**
     * How long the high frequencies ring, from 0.0 (dark) to 1.0 (bright).
     * At 4000 Hz they decay by 60 dB in 0.3 to 7.0 seconds.
     */
    val brightness = UnitInputPort("Brightness", 0.5)

    /**
     * Stiffness of the string. This is B in the equation for a [DispersionFilter].
     * Zero is a perfectly flexible string with exact harmonics.
     */
    val inharmonicity = UnitInputPort("Inharmonicity", 3.0e-4)

    private val lossFilter = OnePoleLowPass()
    private val dispersion = DispersionFilter(BASS_STAGES)
    private val bridge = BridgeFilter(ceil(bridgePosition * MAX_FRAME_RATE / minFrequency).toInt())
    private var designFrequency = -1.0
    private var designBrightness = -1.0
    private var designInharmonicity = -1.0
    private var designDecay = -1.0

    init {
        addPort(brightness)
        addPort(inharmonicity)
        brightness.setup(0.0, 0.5, 1.0)
        inharmonicity.setup(0.0, 3.0e-4, 0.02)
    }

    override fun updateLoopFilter(frequency: Double, omega: Double): Boolean {
        val currentBrightness = brightness.getValues()[0].toDouble()
        val currentInharmonicity = inharmonicity.getValues()[0].toDouble()
        val currentDecay = decay.getValues()[0].toDouble()
        // The design is slow, so do not repeat it for a small pitch bend. The string will still be in tune.
        val needsDesign = abs(frequency - designFrequency) >= (MAX_BEND * designFrequency) ||
                currentBrightness != designBrightness || currentInharmonicity != designInharmonicity
        if (!needsDesign && currentDecay == designDecay) return false

        if (needsDesign) designFrequency = frequency
        designDecay = currentDecay
        val bridgeLength = updateBridge(designFrequency, currentDecay)
        if (!needsDesign) return true

        designBrightness = currentBrightness
        designInharmonicity = currentInharmonicity
        lossFilter.pole = calculatePole(frequency, currentBrightness.coerceIn(0.0, 1.0)).toFloat()
        // Leave enough delay for the fractional delay line.
        val available = (frameRate / frequency) - lossFilter.phaseDelayAt(omega) - bridgeLength -
                FractionalDelay.MIN_DELAY
        dispersion.design(
            frequency = frequency,
            inharmonicity = currentInharmonicity,
            frameRate = frameRate,
            numStages = when {
                frequency < BASS_FREQUENCY -> BASS_STAGES
                frequency < TREBLE_FREQUENCY -> MIDDLE_STAGES
                else -> TREBLE_STAGES
            },
            maxDelay = max(0.0, available),
            otherDelayAt = lossFilter::phaseDelayAt,
        )
        return true
    }

    /** @return delay of the bridge filter in frames, without the echo */
    private fun updateBridge(frequency: Double, seconds: Double): Int {
        val period = frameRate / frequency
        // Short strings need all of their delay for the dispersion filter, and have few partials.
        val length = if (period < MIN_BRIDGE_PERIOD) 0 else (bridgePosition * period).toInt()
        val lossPerTrip = 1.0 - 10.0.pow(-3.0 / (max(seconds, 0.01) * frequency))
        // Long heavy strings are affected less by the bridge.
        val tuningSpread = BRIDGE_TUNING_SPREAD * min(1.0, frequency / BRIDGE_FREQUENCY)
        bridge.setup(length, tuningSpread, min(BRIDGE_LOSS_SPREAD * lossPerTrip, MAX_BRIDGE_LOSS))
        return length
    }

    /** Find the pole that makes the high frequencies decay in the time set by the brightness. */
    private fun calculatePole(frequency: Double, brightness: Double): Double {
        val reference = max(REFERENCE_FREQUENCY, 2.0 * frequency).coerceAtMost(0.4 * frameRate)
        // Losses in a string increase with frequency.
        val seconds = MIN_HIGH_DECAY * (MAX_HIGH_DECAY / MIN_HIGH_DECAY).pow(brightness) *
                min(1.0, REFERENCE_FREQUENCY / reference)
        val gain = 10.0.pow(-3.0 / (seconds * frequency)) // for one trip around the loop
        // Solve (1 - p)^2 / (1 - 2 * p * cos(omega) + p^2) = gain^2
        val gainSquared = gain * gain
        val a = 1.0 - gainSquared
        val b = 1.0 - (gainSquared * cos(2.0 * PI * reference / frameRate))
        return ((b - sqrt((b * b) - (a * a))) / a).coerceIn(0.0, MAX_POLE)
    }

    override fun filterLoop(input: Float): Float = bridge.process(dispersion.process(lossFilter.process(input)))

    override fun loopFilterDelayAt(omega: Double): Double =
        lossFilter.phaseDelayAt(omega) + dispersion.phaseDelayAt(omega) + bridge.phaseDelayAt(omega)

    override fun loopFilterGainAt(omega: Double): Double = lossFilter.gainAt(omega) * bridge.gainAt(omega)

    override fun clearLoopFilter() {
        lossFilter.clear()
        dispersion.clear()
        bridge.clear()
    }

    companion object {
        /** Most phase shift of a partial by the bridge, in radians. */
        private const val BRIDGE_TUNING_SPREAD = 0.05
        private const val BRIDGE_FREQUENCY = 80.0

        /** Relative to the loss at the fundamental. Some partials will decay this much faster. */
        private const val BRIDGE_LOSS_SPREAD = 2.0
        private const val MAX_BRIDGE_LOSS = 0.05
        private const val MIN_BRIDGE_PERIOD = 60.0

        // Low strings have more audible partials, so they need more stages to match the stiffness.
        private const val BASS_STAGES = 8
        private const val MIDDLE_STAGES = 4
        private const val TREBLE_STAGES = 2
        private const val BASS_FREQUENCY = 85.0
        private const val TREBLE_FREQUENCY = 540.0

        /** Largest change in frequency, as a fraction, before the filters are designed again. */
        private const val MAX_BEND = 0.02

        private const val REFERENCE_FREQUENCY = 4000.0
        private const val MIN_HIGH_DECAY = 0.3
        private const val MAX_HIGH_DECAY = 7.0
        private const val MAX_POLE = 0.95
    }
}
