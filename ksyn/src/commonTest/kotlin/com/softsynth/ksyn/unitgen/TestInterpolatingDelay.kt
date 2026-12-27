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
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals

/** The delay must stay constant when the read index wraps around the circular buffer. */
class TestInterpolatingDelay {

    /**
     * Delay a ramp that rises by 1.0 per frame, so the output reveals the actual delay in frames.
     */
    private fun checkRamp(
        numFrames: Int,
        delayFrames: Double,
        expectedDelay: Double = delayFrames,
        tolerance: Double = 0.001
    ) {
        val delay = InterpolatingDelay()
        delay.allocate(numFrames)
        // Write to the port buffers because the unit is not running in an engine.
        // An InterpolatingDelay without an engine assumes this frame rate.
        delay.delay.getValues().fill((delayFrames / 44100.0).toFloat())
        val inputs = delay.input.getValues()
        val outputs = delay.output.getValues()

        var frame = 0
        while (frame < 5 * numFrames) {
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                inputs[i] = (frame + i).toFloat()
            }
            delay.generate()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                // The buffer is silent before the ramp starts.
                val expected = max(0.0, frame + i - expectedDelay)
                assertEquals(
                    expected, outputs[i].toDouble(), tolerance,
                    "frame ${frame + i}, numFrames = $numFrames, delayFrames = $delayFrames"
                )
            }
            frame += Synthesizer.FRAMES_PER_BLOCK
        }
    }

    @Test
    fun testWholeFrameDelay() {
        checkRamp(40, 7.0)
    }

    @Test
    fun testFractionalDelay() {
        // These all interpolate across the guard point once per trip around the buffer.
        for (delayFrames in listOf(0.5, 1.25, 7.4, 36.75)) {
            checkRamp(40, delayFrames)
        }
    }

    @Test
    fun testBufferSizeIsMultipleOfBlockSize() {
        checkRamp(8 * Synthesizer.FRAMES_PER_BLOCK, 7.4)
    }

    @Test
    fun testLargeBuffer() {
        // Allow for Float rounding because the ramp and the read index get large.
        checkRamp(44100, 13671.0, tolerance = 0.03)
        checkRamp(44100, 13671.4, tolerance = 0.03)
    }

    @Test
    fun testMaximumDelay() {
        checkRamp(40, 38.0)
        // Longer delays are clipped.
        checkRamp(40, 100.0, expectedDelay = 38.0)
    }

    @Test
    fun testTinyDelay() {
        // When the cursor is zero, the wrapped read index rounds up to numFrames.
        // That must not read past the guard point.
        checkRamp(40, 1.0e-7)
    }
}
