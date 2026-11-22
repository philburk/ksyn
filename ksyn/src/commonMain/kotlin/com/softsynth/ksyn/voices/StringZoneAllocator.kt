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

/**
 * Allocates string voices based on pitch zones corresponding to the open-string tuning
 * of a multi-string instrument (e.g., a 4-string violin tuned G3=55, D4=62, A4=69, E5=76).
 *
 * Each voice models one physical string and is monophonic:
 * - A note with [pitch] is assigned to the highest string whose open-string pitch is <= [pitch]
 *   (or string 0 if [pitch] is below the lowest open string).
 * - If that string is already playing an earlier note with a different tag, the new note takes
 *   over the string (monophonic legato / re-articulation on that string), and a subsequent
 *   [off] for the old tag is ignored.
 */
class StringZoneAllocator<T>(
    things: Array<T>,
    openStringPitches: DoubleArray,
) : OnOffAllocator<T>(things) {

    var openStringPitches: DoubleArray = openStringPitches.copyOf()
        set(value) {
            require(value.isNotEmpty()) { "openStringPitches must not be empty." }
            field = value.copyOf()
        }

    init {
        require(things.isNotEmpty()) { "StringZoneAllocator requires at least one voice." }
        require(openStringPitches.isNotEmpty()) { "openStringPitches must not be empty." }
    }

    /**
     * Find the string index (0 .. things.lastIndex) whose open pitch is the highest <= [pitch].
     */
    fun selectStringIndex(pitch: Double): Int {
        val trackers = getTrackers()
        val maxIndex = minOf(trackers.size, openStringPitches.size) - 1
        var selected = 0
        for (i in 0..maxIndex) {
            if (pitch >= openStringPitches[i]) {
                selected = i
            } else {
                break
            }
        }
        return selected
    }

    override fun on(tag: Int): T {
        return on(tag, tag.toDouble())
    }

    override fun on(tag: Int, pitch: Double): T {
        val trackers = getTrackers()
        // If this exact tag is already on a tracker, reuse it unless pitch moved to another string.
        val existing = findVoiceTracker(tag)
        val stringIndex = selectStringIndex(pitch)
        val targetTracker = trackers[stringIndex]
        if (existing != null && existing !== targetTracker) {
            existing.off()
            existing.tag = -1
        }
        targetTracker.tag = tag
        targetTracker.whenTick = nextTick()
        targetTracker.on = true
        return targetTracker.thing
    }
}
