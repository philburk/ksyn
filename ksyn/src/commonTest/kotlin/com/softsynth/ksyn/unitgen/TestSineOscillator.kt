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

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class TestSineOscillator {

    @Test
    fun testFastSinIsAccurateOverTheFullCycle() {
        // The Taylor expansion is least accurate far from zero, so include both ends.
        val steps = 2000
        for (i in -steps..steps) {
            val phase = i.toDouble() / steps
            assertEquals(sin(phase * PI), SineOscillator.fastSin(phase), 1.0e-7, "at phase $phase")
        }
    }

    @Test
    fun testFastSinHasNoJumpWhereThePhaseWraps() {
        assertEquals(SineOscillator.fastSin(1.0), SineOscillator.fastSin(-1.0), 1.0e-12)
    }
}
