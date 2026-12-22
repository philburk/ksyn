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
 * Musical articulations shared across instrument types so each articulation
 * has a single unique enum index.
 *
 * [NORMAL] is first (matching the MIDI 2.0 Orchestral Profile default when no
 * articulation is specified in a score).
 *
 * Each articulation has the type and subclass used by the MIDI 2.0 Orchestral Articulation Profile.
 * The profile sometimes uses one code for different techniques on strings and winds,
 * for example [TREMOLO] and [SNAP]. Those share an entry here.
 *
 * Add new entries at the end so that the existing indices do not change.
 *
 * @property displayName name to show in a user interface
 * @property midiAttributeType Note On Attribute Type from the MIDI profile
 * @property midiSubclass articulation within the attribute type
 */
enum class Articulation(
    val displayName: String,
    val midiAttributeType: Int,
    val midiSubclass: Int,
) {
    /** Default articulation when none is specified in a score. */
    NORMAL("Normal", 0x10, 0x0),

    /**
     * Con sordino: muted, veiled tone with reduced brightness and body resonance.
     * A soft subtone on a reed.
     *
     * The MIDI profile treats a mute as a controller and not as an articulation,
     * so this is sent as [NORMAL] and cannot be received.
     */
    MUTE("Mute", 0x10, 0x0),

    /** Short, detached stroke damped by keeping the bow on the string. */
    STACCATO("Staccato", 0x11, 0x0),

    /** Very short, detached stroke (or bounced bow stroke on strings). */
    STACCATISSIMO("Staccatissimo", 0x11, 0x4),

    /** Plucked note with natural string decay. */
    PIZZICATO("Pizzicato", 0x11, 0xA),

    /**
     * Sustained, full-value note.
     *
     * The MIDI profile does not have this articulation,
     * so this is sent as [NORMAL] and cannot be received.
     */
    TENUTO("Tenuto", 0x10, 0x0),

    /** Son file (spun tone): slow crescendo swell and gradual fade. */
    SON_FILE("Son File", 0x15, 0xB),

    /** Strong accented initial attack followed by a sustained body. */
    MARCATO("Marcato", 0x10, 0x6),

    /** Smoothly connected to the previous note, without a new attack, when the notes overlap. */
    LEGATO("Legato", 0x10, 0x2),

    /** Rapid repetition: bowed tremolo on strings, flutter tongue on winds. */
    TREMOLO("Tremolo / Flutter Tongue", 0x12, 0x0),

    /** Rough tone from singing or growling while blowing. */
    GROWL("Growl", 0x12, 0x1),

    /** Percussive pop: string snapped against the fingerboard, or the tongue slapped on a reed. */
    SNAP("Bartok Pizz / Slap Tongue", 0x11, 0xB),

    /** Slide up to the pitch at the start of the note. */
    SCOOP("Scoop", 0x15, 0x3),

    /** Slide down from the pitch at the end of the note. */
    FALL("Fall", 0x15, 0x0),

    /** Slide up from the pitch at the end of the note. */
    DOIT("Doit", 0x15, 0x2),
    ;

    companion object {
        /**
         * Find the articulation for a code from the MIDI 2.0 Orchestral Articulation Profile.
         *
         * When the subclass is not supported, this falls back to subclass zero of the same type,
         * and then to [NORMAL], as recommended by the profile.
         */
        fun fromMidi(attributeType: Int, subclass: Int): Articulation {
            // NORMAL is before the other entries that use the same code.
            return find(attributeType, subclass) ?: find(attributeType, 0) ?: NORMAL
        }

        private fun find(attributeType: Int, subclass: Int): Articulation? =
            entries.firstOrNull { it.midiAttributeType == attributeType && it.midiSubclass == subclass }
    }
}
