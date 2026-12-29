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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestBridgeFilter {

    @Test
    fun testResponseMatchesFormulas() {
        val filter = BridgeFilter(50)
        filter.setup(37, 0.05, 0.02)
        val response = FloatArray(400) { filter.process(if (it == 0) 1.0f else 0.0f) }
        for (i in 1..30) {
            val omega = PI * i / 31.0
            // Undo the expected delay so that only the gain is left.
            val delay = filter.phaseDelayAt(omega)
            var real = 0.0
            var imaginary = 0.0
            for ((n, value) in response.withIndex()) {
                real += value * cos(omega * (n - delay))
                imaginary -= value * sin(omega * (n - delay))
            }
            assertEquals(filter.gainAt(omega), real, 1.0e-4, "gain at $omega")
            assertEquals(0.0, imaginary, 1.0e-4, "phase at $omega")
        }
    }

    @Test
    fun testGainIsNeverAboveOne() {
        for (lossSpread in listOf(0.0, 0.001, 0.05)) {
            val filter = BridgeFilter(50)
            filter.setup(37, 0.05, lossSpread)
            val gains = (1..2000).map { filter.gainAt(PI * it / 2000.0) }
            assertTrue(gains.max() <= 1.000001, "max gain = ${gains.max()}")
            assertEquals(1.0 - lossSpread, gains.min(), 0.1 * lossSpread + 1.0e-6)
        }
    }

    @Test
    fun testZeroLengthPassesSignal() {
        val filter = BridgeFilter(50)
        filter.setup(0, 0.05, 0.02)
        assertEquals(0.7f, filter.process(0.7f))
        assertEquals(0.0, filter.phaseDelayAt(0.1))
    }
}
