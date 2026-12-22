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

package com.softsynth.ksyn.voices

import kotlin.test.Test
import kotlin.test.assertEquals

class TestArticulation {

    /** Songs may store the index so it must not change. */
    @Test
    fun testOriginalIndicesHaveNotChanged() {
        val original = listOf(
            Articulation.NORMAL,
            Articulation.MUTE,
            Articulation.STACCATO,
            Articulation.STACCATISSIMO,
            Articulation.PIZZICATO,
            Articulation.TENUTO,
            Articulation.SON_FILE,
            Articulation.MARCATO,
        )
        assertEquals(original, Articulation.entries.take(original.size))
    }

    @Test
    fun testMidiCodesRoundTrip() {
        // These are not in the MIDI profile.
        val oneWay = setOf(Articulation.MUTE, Articulation.TENUTO)
        for (articulation in Articulation.entries) {
            val expected = if (articulation in oneWay) Articulation.NORMAL else articulation
            assertEquals(
                expected,
                Articulation.fromMidi(articulation.midiAttributeType, articulation.midiSubclass),
                "Round trip for $articulation"
            )
        }
    }

    @Test
    fun testMidiFallback() {
        // Unsupported subclass falls back to subclass zero of the same type.
        assertEquals(Articulation.NORMAL, Articulation.fromMidi(0x10, 0x3F))
        assertEquals(Articulation.STACCATO, Articulation.fromMidi(0x11, 0x3F))
        assertEquals(Articulation.TREMOLO, Articulation.fromMidi(0x12, 0x3F))
        assertEquals(Articulation.FALL, Articulation.fromMidi(0x15, 0x3F))
        // Unsupported type falls back to normal.
        assertEquals(Articulation.NORMAL, Articulation.fromMidi(0x13, 0x0))
        assertEquals(Articulation.NORMAL, Articulation.fromMidi(0x00, 0x7))
    }
}
