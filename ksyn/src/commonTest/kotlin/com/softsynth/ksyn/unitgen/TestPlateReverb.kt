/*
 * Copyright 2026 Phil Burk, Mobileer Inc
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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestPlateReverb {

    private fun renderImpulseResponse(
        inputDiffusion: Double,
        decayDiffusion: Double,
        numBlocks: Int = 1200
    ): FloatArray {
        val reverb = PlateReverb()
        reverb.inputDiffusion.set(inputDiffusion)
        reverb.decayDiffusion.set(decayDiffusion)

        val result = FloatArray(numBlocks * Synthesizer.FRAMES_PER_BLOCK * 2)
        var outIndex = 0
        for (block in 0 until numBlocks) {
            val inValues = reverb.input.getValues()
            inValues.fill(0.0f)
            if (block == 0) {
                inValues[0] = 1.0f
            }
            reverb.generate()

            val left = reverb.output.getValues(0)
            val right = reverb.output.getValues(1)
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                result[outIndex++] = left[i]
                result[outIndex++] = right[i]
            }
        }
        return result
    }

    private fun maxAbsDiff(a: FloatArray, b: FloatArray): Float {
        var maxDiff = 0.0f
        for (i in a.indices) {
            val diff = abs(a[i] - b[i])
            if (diff > maxDiff) {
                maxDiff = diff
            }
        }
        return maxDiff
    }

    @Test
    fun testDiffusionPortDefaultsAndBounds() {
        val reverb = PlateReverb()

        assertEquals(1, reverb.inputDiffusion.numParts)
        assertEquals(0.0f, reverb.inputDiffusion.minimum, 1.0e-6f)
        assertEquals(1.0f, reverb.inputDiffusion.defaultValue, 1.0e-6f)
        assertEquals(1.0f, reverb.inputDiffusion.maximum, 1.0e-6f)
        assertEquals(1.0f, reverb.inputDiffusion.get(0), 1.0e-6f)

        assertEquals(1, reverb.decayDiffusion.numParts)
        assertEquals(0.0f, reverb.decayDiffusion.minimum, 1.0e-6f)
        assertEquals(1.0f, reverb.decayDiffusion.defaultValue, 1.0e-6f)
        assertEquals(1.0f, reverb.decayDiffusion.maximum, 1.0e-6f)
        assertEquals(1.0f, reverb.decayDiffusion.get(0), 1.0e-6f)
    }

    @Test
    fun testInputDiffusionChangesImpulseResponse() {
        val zeroDiff = renderImpulseResponse(inputDiffusion = 0.0, decayDiffusion = 1.0)
        val fullDiff = renderImpulseResponse(inputDiffusion = 1.0, decayDiffusion = 1.0)

        // With inputDiffusion = 0.0, input all-passes act as pure delays so early samples are zero,
        // whereas with inputDiffusion = 1.0 they smear the impulse immediately.
        assertEquals(0.0f, zeroDiff[0], 1.0e-6f)
        assertTrue(
            maxAbsDiff(zeroDiff, fullDiff) > 0.01f,
            "Changing inputDiffusion should noticeably change the impulse response"
        )
    }

    @Test
    fun testDecayDiffusionChangesImpulseResponse() {
        val zeroDecayDiff = renderImpulseResponse(inputDiffusion = 1.0, decayDiffusion = 0.0)
        val fullDecayDiff = renderImpulseResponse(inputDiffusion = 1.0, decayDiffusion = 1.0)

        assertTrue(
            maxAbsDiff(zeroDecayDiff, fullDecayDiff) > 0.01f,
            "Changing decayDiffusion should noticeably change the impulse response"
        )
    }

    @Test
    fun testDiffusionClampingAndStability() {
        val clampedLow = renderImpulseResponse(inputDiffusion = -1.0, decayDiffusion = -1.0)
        val exactLow = renderImpulseResponse(inputDiffusion = 0.0, decayDiffusion = 0.0)
        assertEquals(0.0f, maxAbsDiff(clampedLow, exactLow), 1.0e-6f)

        val clampedHigh = renderImpulseResponse(inputDiffusion = 2.0, decayDiffusion = 2.0)
        val exactHigh = renderImpulseResponse(inputDiffusion = 1.0, decayDiffusion = 1.0)
        assertEquals(0.0f, maxAbsDiff(clampedHigh, exactHigh), 1.0e-6f)

        // Verify long-term stability with out-of-range values even after random modulation engages.
        val longRun = renderImpulseResponse(inputDiffusion = 2.0, decayDiffusion = 2.0, numBlocks = 10000)
        for (sample in longRun) {
            assertTrue(sample.isFinite(), "Sample must remain finite")
            assertTrue(abs(sample) < 10.0f, "Sample magnitude $sample exceeded expected bounds")
        }
    }
}
