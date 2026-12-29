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

package com.softsynth.ksyn.dsp

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Makes each partial of a string a little different, like the bridge of a real instrument.
 *
 * The bridge moves more easily at some frequencies than at others. So some partials decay faster
 * than their neighbors, and some are a little out of tune.
 *
 * Put this inside the feedback loop of a string model. It is a delay with a weak echo:
 *
 * <pre>
 * H(z) = scale * (-a + z^-length) / (1 - b * z^-length)
 * </pre>
 *
 * If a equals b then this is an allpass filter that only changes the tuning.
 * The gain is never more than 1.0 so it cannot make the loop unstable.
 *
 * @param maxLength longest delay in frames
 */
class BridgeFilter(maxLength: Int) {
    private val buffer = FloatArray(maxLength)
    private var cursor = 0
    private var length = 0
    private var a = 0.0f
    private var b = 0.0f
    private var scale = 1.0f

    fun process(input: Float): Float {
        if (length == 0) return input
        val delayed = buffer[cursor]
        val x = input + (b * delayed)
        buffer[cursor] = x
        cursor++
        if (cursor >= length) cursor = 0
        return scale * (delayed - (a * x))
    }

    /**
     * @param newLength delay in frames, or zero to pass the signal unchanged
     * @param tuningSpread most phase shift in radians, should be much less than 1.0
     * @param lossSpread largest difference between the losses of two partials, for one trip through the filter
     */
    fun setup(newLength: Int, tuningSpread: Double, lossSpread: Double) {
        val limitedLength = newLength.coerceIn(0, buffer.size)
        if (limitedLength != length) {
            length = limitedLength
            clear()
        }
        val average = 0.5 * tuningSpread
        val difference = 0.5 * lossSpread
        a = (average + (0.5 * difference)).toFloat()
        b = (average - (0.5 * difference)).toFloat()
        // The gain is highest or lowest when the echo is exactly in phase or out of phase.
        scale = (1.0 / max((1.0 + a) / (1.0 + b), (1.0 - a) / (1.0 - b))).toFloat()
    }

    /** Set the internal state to zero. */
    fun clear() {
        buffer.fill(0.0f)
        cursor = 0
    }

    /** @return gain at a radian frequency, 2 * PI * frequency / frameRate */
    fun gainAt(omega: Double): Double {
        if (length == 0) return 1.0
        val angle = omega * length
        return scale * hypot(1.0 - (a * cos(angle)), a * sin(angle)) /
                hypot(1.0 - (b * cos(angle)), b * sin(angle))
    }

    /** @return delay in frames of a sine wave at a radian frequency greater than zero */
    fun phaseDelayAt(omega: Double): Double {
        if (length == 0) return 0.0
        val angle = omega * length
        val zeroPhase = atan2(-a * sin(angle), 1.0 - (a * cos(angle)))
        val polePhase = atan2(b * sin(angle), 1.0 - (b * cos(angle)))
        return length - ((zeroPhase - polePhase) / omega)
    }
}
