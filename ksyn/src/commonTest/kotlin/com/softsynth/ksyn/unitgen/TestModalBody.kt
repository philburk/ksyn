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
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

class TestModalBody {

    private fun measureSineResponse(bodySize: Double, testFrequency: Double): Double {
        val osc = SineOscillator(testFrequency, 0.5)
        val body = ModalBody()
        body.bodySize.set(bodySize)
        body.bodyMix.set(1.0)
        body.resonance.set(1.0)
        osc.output.connect(body.input)

        // Let filters settle, then measure RMS.
        repeat(800) {
            osc.generate()
            body.generate()
        }
        var sumSq = 0.0
        val measureBlocks = 400
        repeat(measureBlocks) {
            osc.generate()
            body.generate()
            val out = body.output.getValues()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                val v = out[i].toDouble()
                assertTrue(v.isFinite(), "ModalBody output must stay finite")
                sumSq += v * v
            }
        }
        return sqrt(sumSq / (measureBlocks * Synthesizer.FRAMES_PER_BLOCK))
    }

    @Test
    fun testBodySizeShiftsResonanceDownward() {
        // Violin default A0 mode is around 280 Hz; cello (bodySize = 2.5) shifts A0 near 112 Hz.
        val violinAt280 = measureSineResponse(bodySize = 1.0, testFrequency = 280.0)
        val violinAt112 = measureSineResponse(bodySize = 1.0, testFrequency = 112.0)

        val celloAt112 = measureSineResponse(bodySize = 2.5, testFrequency = 112.0)
        val celloAt280 = measureSineResponse(bodySize = 2.5, testFrequency = 280.0)

        assertTrue(
            violinAt280 > violinAt112 * 2.0,
            "Violin body should resonate strongly near 280 Hz ($violinAt280) vs 112 Hz ($violinAt112)"
        )
        assertTrue(
            celloAt112 > celloAt280 * 1.5,
            "Cello body (size=2.5) should resonate more strongly near 112 Hz ($celloAt112) than 280 Hz ($celloAt280)"
        )
    }

    @Test
    fun testZeroBodyMixPassesDrySignal() {
        val osc = SineOscillator(330.0, 0.4)
        val body = ModalBody()
        body.bodyMix.set(0.0)
        osc.output.connect(body.input)

        repeat(50) {
            osc.generate()
            body.generate()
            val expected = osc.output.getValues()
            val actual = body.output.getValues()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                val diff = kotlin.math.abs(expected[i] - actual[i])
                assertTrue(diff < 1.0e-5f, "With bodyMix=0, output should match dry input")
            }
        }
    }
}
