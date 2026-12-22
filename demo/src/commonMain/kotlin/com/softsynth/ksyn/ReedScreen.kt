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

package com.softsynth.ksyn

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.softsynth.audiobridge.AudioResult
import com.softsynth.ksyn.compose.BlackWhiteKeyboard
import com.softsynth.ksyn.compose.Oscilloscope
import com.softsynth.ksyn.compose.PortFader
import com.softsynth.ksyn.compose.UnitGeneratorFaders
import com.softsynth.ksyn.unitgen.EnvelopeAttackDecay
import com.softsynth.ksyn.unitgen.EnvelopeDAHDSR
import com.softsynth.ksyn.unitgen.LineOut
import com.softsynth.ksyn.unitgen.LinearRamp
import com.softsynth.ksyn.unitgen.PitchDetector
import com.softsynth.ksyn.unitgen.ReedPipe
import com.softsynth.ksyn.unitgen.ScopeProbe
import com.softsynth.ksyn.unitgen.WhiteNoise
import com.softsynth.math.AudioMath
import kotlinx.coroutines.delay
import kotlin.math.log2

/** Starting point for exploring the raw reed model. */
private class ReedSettings(
    val name: String,
    val baseMidiNote: Int,
    val conicity: Double,
    val stiffness: Double,
    val brightness: Double,
    val noise: Double,
)

private val REED_SETTINGS = listOf(
    ReedSettings("Clarinet", 48, conicity = 0.0, stiffness = 0.55, brightness = 0.55, noise = 0.03),
    ReedSettings("Oboe", 60, conicity = 1.0, stiffness = 0.75, brightness = 0.95, noise = 0.02),
    ReedSettings("Bassoon", 36, conicity = 0.9, stiffness = 0.65, brightness = 0.70, noise = 0.03),
    ReedSettings("Sax", 48, conicity = 1.0, stiffness = 0.60, brightness = 0.80, noise = 0.04),
)

class ReedPlayer : KSynPlayable() {
    val synth = KSyn.createSynthesizer()
    private val ksynAudioBridge = KSynAudioBridge(synth)
    private val lineOut = LineOut()
    private val scope = ScopeProbe(numChannels = 1)
    val pitchDetector = PitchDetector()

    val reedPipe = ReedPipe()
    val breathEnvelope = EnvelopeDAHDSR()
    val tongueEnvelope = EnvelopeAttackDecay()
    private val tongueNoise = WhiteNoise()
    private val frequencyRamp = LinearRamp()

    var baseMidiNote by mutableIntStateOf(48)
    var activeNote by mutableIntStateOf(57)
    var settingsIndex by mutableIntStateOf(0)

    /** Notes that are held down, most recent last. */
    private val heldNotes = mutableListOf<Int>()

    init {
        for (unit in listOf(
            frequencyRamp, breathEnvelope, tongueEnvelope, tongueNoise,
            reedPipe, lineOut, scope, pitchDetector
        )) {
            synth.add(unit)
        }
        frequencyRamp.time.set(SLUR_SECONDS)
        frequencyRamp.input.set(AudioMath.pitchToFrequency(activeNote.toDouble()))
        frequencyRamp.output.connect(reedPipe.frequency)

        // Full sustain so that the Breath fader works while a note is held.
        breathEnvelope.attack.set(0.02)
        breathEnvelope.sustain.set(1.0)
        breathEnvelope.release.set(0.08)
        breathEnvelope.amplitude.set(0.75)
        breathEnvelope.output.connect(reedPipe.breathPressure)

        // A soft puff of noise when the tongue releases the reed. A very short one sounds like a click.
        tongueEnvelope.attack.set(0.005)
        tongueEnvelope.decay.set(0.10) // to -90 dB
        tongueEnvelope.amplitude.set(0.12)
        tongueEnvelope.output.connect(tongueNoise.amplitude)
        tongueNoise.output.connect(reedPipe.input)

        reedPipe.output.connect(0, lineOut.input, 0)
        reedPipe.output.connect(0, lineOut.input, 1)
        reedPipe.output.connect(scope.input)
        reedPipe.output.connect(pitchDetector.input)

        useSettings(0)

        lineOut.start()
        scope.start()
        pitchDetector.start()
    }

    fun useSettings(index: Int) {
        val settings = REED_SETTINGS[index]
        settingsIndex = index
        baseMidiNote = settings.baseMidiNote
        reedPipe.conicity.set(settings.conicity)
        reedPipe.reedStiffness.set(settings.stiffness)
        reedPipe.brightness.set(settings.brightness)
        reedPipe.breathNoise.set(settings.noise)
    }

    /** Notes that overlap are slurred. Otherwise they are tongued. */
    fun noteOn(note: Int) {
        val slurred = heldNotes.isNotEmpty()
        heldNotes.remove(note)
        heldNotes.add(note)
        changePitch(note)
        if (!slurred) {
            breathEnvelope.input.on()
            tongueEnvelope.input.trigger()
        }
    }

    fun noteOff(note: Int) {
        heldNotes.remove(note)
        val previousNote = heldNotes.lastOrNull()
        if (previousNote == null) {
            breathEnvelope.input.off()
        } else if (previousNote != activeNote) {
            changePitch(previousNote)
        }
    }

    private fun changePitch(note: Int) {
        activeNote = note
        frequencyRamp.input.set(AudioMath.pitchToFrequency(note.toDouble()))
    }

    override fun start(): AudioResult = ksynAudioBridge.start()

    override fun stop() = ksynAudioBridge.stop()

    override fun getScopeProbe(): ScopeProbe = scope

    companion object {
        private const val SLUR_SECONDS = 0.01
    }
}

class ReedScreen : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val player = remember { ReedPlayer() }
        val focusRequester = remember { FocusRequester() }
        val activeKeys = remember { mutableMapOf<Int, Int>() } // key index to MIDI note

        var pitchText by remember { mutableStateOf("Detected: -") }
        var isConfident by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }

        LaunchedEffect(player) {
            while (true) {
                delay(100)
                isConfident = player.pitchDetector.confidence.value.toDouble() > 0.5
                if (isConfident) {
                    val period = player.pitchDetector.period.value.toDouble().coerceAtLeast(1.0)
                    val detected = player.synth.frameRate / period
                    val expected = AudioMath.pitchToFrequency(player.activeNote.toDouble())
                    val cents = 1200.0 * log2(detected / expected)
                    pitchText = "Detected: ${roundToPlaces(detected, 1)} Hz (${roundToPlaces(cents, 1)} cents)"
                }
            }
        }

        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState())
                    .onPreviewKeyEvent { event ->
                        val index = KEYBOARD_KEY_LIST.indexOf(event.key)
                        if (index < 0) {
                            false
                        } else if (event.type == KeyEventType.KeyDown) {
                            // Ignore auto-repeat.
                            if (index !in activeKeys) {
                                val note = player.baseMidiNote + index
                                activeKeys[index] = note
                                player.noteOn(note)
                            }
                            true
                        } else if (event.type == KeyEventType.KeyUp) {
                            activeKeys.remove(index)?.let { player.noteOff(it) }
                            true
                        } else {
                            false
                        }
                    }
                    .focusRequester(focusRequester)
                    .focusable()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        focusRequester.requestFocus()
                    },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = { navigator.pop() }) {
                        Text("Go Back")
                    }
                    Text("Reed Pipe", style = MaterialTheme.typography.titleMedium)
                    Text(
                        formatMidiNote(player.activeNote),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    REED_SETTINGS.forEachIndexed { index, settings ->
                        Button(
                            onClick = {
                                player.useSettings(index)
                                focusRequester.requestFocus()
                            },
                            colors = if (player.settingsIndex == index) {
                                ButtonDefaults.buttonColors()
                            } else {
                                ButtonDefaults.outlinedButtonColors()
                            },
                        ) {
                            Text(settings.name)
                        }
                    }
                }

                PortFader(
                    player.breathEnvelope.amplitude,
                    0.0f,
                    player.reedPipe.breathPressure.maximum.toFloat(),
                    name = "Breath",
                )
                PortFader(player.breathEnvelope.attack, 0.005f, 0.5f, isExponential = true, name = "Attack")
                PortFader(player.tongueEnvelope.amplitude, 0.0f, 1.0f, name = "Tongue")
                PortFader(player.tongueEnvelope.decay, 0.01f, 0.5f, isExponential = true, name = "Tongue Decay")
                UnitGeneratorFaders(player.reedPipe, presetKey = player.settingsIndex)

                Text(
                    pitchText,
                    color = if (isConfident) MaterialTheme.colorScheme.primary else Color.Gray,
                    style = MaterialTheme.typography.bodySmall,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "Keys: z s x d c ...  Overlap notes to slur.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = {
                        player.baseMidiNote = (player.baseMidiNote - 12).coerceAtLeast(36)
                        focusRequester.requestFocus()
                    }) { Text("Oct -") }
                    Button(onClick = {
                        player.baseMidiNote = (player.baseMidiNote + 12).coerceAtMost(72)
                        focusRequester.requestFocus()
                    }) { Text("Oct +") }
                }

                BlackWhiteKeyboard(
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    startingNote = player.baseMidiNote,
                    numNotes = 25,
                    onKeyDown = { note ->
                        player.noteOn(note)
                        focusRequester.requestFocus()
                    },
                    onKeyUp = { note -> player.noteOff(note) },
                )

                Oscilloscope(
                    probe = player.getScopeProbe(),
                    modifier = Modifier.fillMaxWidth().height(150.dp),
                )
            }
        }

        DisposableEffect(Unit) {
            val result = player.start()
            if (result != AudioResult.OK) {
                println("Failed to open audio bridge: $result")
            }
            onDispose {
                player.stop()
            }
        }
    }
}
