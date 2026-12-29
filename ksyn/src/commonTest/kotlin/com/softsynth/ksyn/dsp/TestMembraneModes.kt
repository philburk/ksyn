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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestMembraneModes {

    @Test
    fun testRatiosMatchTextbook() {
        val expected = listOf(1.0, 1.593, 2.136, 2.295, 2.653, 2.917, 3.156, 3.500, 3.598)
        expected.forEachIndexed { i, ratio -> assertEquals(ratio, MembraneModes.ratioAt(i), 0.001, "Mode $i") }
        assertEquals(listOf(0, 1, 2, 0, 3, 1), (0 until 6).map { MembraneModes.diametersAt(it) })
    }

    @Test
    fun testRatiosRise() {
        for (i in 1 until MembraneModes.MAX_MODES) {
            assertTrue(MembraneModes.ratioAt(i) > MembraneModes.ratioAt(i - 1), "Mode $i")
        }
    }

    @Test
    fun testCenterOnlyMovesRoundModes() {
        for (i in 0 until MembraneModes.MAX_MODES) {
            val shape = abs(MembraneModes.shapeAt(i, 0.0))
            if (MembraneModes.diametersAt(i) == 0) {
                assertTrue(shape > 1.0, "Round mode $i should move")
            } else {
                assertTrue(shape < 1.0e-9, "Mode $i should not move")
            }
        }
    }

    @Test
    fun testEdgeDoesNotMove() {
        for (i in 0 until MembraneModes.MAX_MODES) {
            assertTrue(abs(MembraneModes.shapeAt(i, 1.0)) < 1.0e-6, "Mode $i")
        }
    }
}
