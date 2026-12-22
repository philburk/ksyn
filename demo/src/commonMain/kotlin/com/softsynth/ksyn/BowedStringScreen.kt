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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.softsynth.audiobridge.AudioResult
import com.softsynth.ksyn.compose.BlackWhiteKeyboard
import com.softsynth.ksyn.compose.Oscilloscope
import com.softsynth.ksyn.data.FloatSample
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.unitgen.AsymptoticRamp
import com.softsynth.ksyn.unitgen.BowedString
import com.softsynth.ksyn.unitgen.FixedRateMonoReader
import com.softsynth.ksyn.unitgen.LineOut
import com.softsynth.ksyn.unitgen.ModalBody
import com.softsynth.ksyn.unitgen.PitchDetector
import com.softsynth.ksyn.unitgen.ScopeProbe
import com.softsynth.math.AudioMath
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import kotlin.random.Random
import kotlin.time.TimeSource

private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

internal fun formatMidiNote(midiNote: Int): String {
    val name = NOTE_NAMES[((midiNote % 12) + 12) % 12]
    val octave = (midiNote / 12) - 1
    return "$name$octave"
}

class BowedStringPlayer : KSynPlayable() {
    val synth = KSyn.createSynthesizer()
    private val ksynAudioBridge = KSynAudioBridge(synth)
    private val lineOut = LineOut()
    val scope = ScopeProbe(numChannels = 1)
    val pitchDetector = PitchDetector()

    private val bowedString = BowedString(minFrequency = 40.0)
    private val modalBody = ModalBody()
    private val bowVelocityRamp = AsymptoticRamp()
    private val bowPressureRamp = AsymptoticRamp()
    private val pluckReader = FixedRateMonoReader()
    private val dampReader = FixedRateMonoReader()

    var frequencyHz by mutableFloatStateOf(293.66f)
    var bowPosition by mutableFloatStateOf(0.14f)
    var decay by mutableFloatStateOf(3.0f)
    var brightness by mutableFloatStateOf(0.55f)
    var bodySize by mutableFloatStateOf(1.0f)
    var resonance by mutableFloatStateOf(1.0f)
    var bodyMix by mutableFloatStateOf(0.75f)

    var currentBowVelocity by mutableFloatStateOf(0.0f)
    var currentBowPressure by mutableFloatStateOf(0.0f)

    var baseMidiNote by mutableIntStateOf(60)
    var activeNote by mutableStateOf<Int?>(62)
    var pizzicatoEnabled by mutableStateOf(false)
    var activeSizePreset by mutableStateOf("Violin")

    init {
        for (unit in listOf(
            bowVelocityRamp, bowPressureRamp, pluckReader, dampReader,
            bowedString, modalBody, lineOut, scope, pitchDetector
        )) {
            synth.add(unit)
        }

        bowVelocityRamp.halfLife.set(0.012)
        bowPressureRamp.halfLife.set(0.012)
        bowVelocityRamp.input.set(0.0)
        bowPressureRamp.input.set(0.0)

        bowVelocityRamp.output.connect(bowedString.bowVelocity)
        bowPressureRamp.output.connect(bowedString.bowPressure)
        pluckReader.output.connect(bowedString.input)
        dampReader.output.connect(bowedString.fingerDamping)

        bowedString.output.connect(modalBody.input)
        modalBody.output.connect(0, lineOut.input, 0)
        modalBody.output.connect(0, lineOut.input, 1)
        modalBody.output.connect(scope.input)
        modalBody.output.connect(pitchDetector.input)

        applyParameters()

        lineOut.start()
        scope.start()
        pitchDetector.start()
    }

    private fun applyParameters() {
        bowedString.frequency.set(frequencyHz.toDouble())
        bowedString.bowPosition.set(bowPosition.toDouble())
        bowedString.decay.set(decay.toDouble())
        bowedString.brightness.set(brightness.toDouble())
        modalBody.bodySize.set(bodySize.toDouble())
        modalBody.resonance.set(resonance.toDouble())
        modalBody.bodyMix.set(bodyMix.toDouble())
    }

    fun updateFrequency(hz: Float, midiNote: Int? = null) {
        frequencyHz = hz.coerceIn(45.0f, 1600.0f)
        if (midiNote != null) activeNote = midiNote
        bowedString.frequency.set(frequencyHz.toDouble())
    }

    fun updateBowPosition(value: Float) {
        bowPosition = value.coerceIn(0.04f, 0.5f)
        bowedString.bowPosition.set(bowPosition.toDouble())
    }

    fun updateDecay(value: Float) {
        decay = value.coerceIn(0.1f, 15.0f)
        bowedString.decay.set(decay.toDouble())
    }

    fun updateBrightness(value: Float) {
        brightness = value.coerceIn(0.0f, 1.0f)
        bowedString.brightness.set(brightness.toDouble())
    }

    fun updateBodySize(value: Float, presetLabel: String = "Custom") {
        bodySize = value.coerceIn(0.5f, 3.5f)
        activeSizePreset = presetLabel
        modalBody.bodySize.set(bodySize.toDouble())
    }

    fun updateResonance(value: Float) {
        resonance = value.coerceIn(0.2f, 3.0f)
        modalBody.resonance.set(resonance.toDouble())
    }

    fun updateBodyMix(value: Float) {
        bodyMix = value.coerceIn(0.0f, 1.0f)
        modalBody.bodyMix.set(bodyMix.toDouble())
    }

    fun setBow(velocity: Float, pressure: Float) {
        val clampedVel = velocity.coerceIn(-1.0f, 1.0f)
        val clampedPress = pressure.coerceIn(0.0f, MAX_BOW_PRESSURE)
        currentBowVelocity = clampedVel
        currentBowPressure = clampedPress
        bowVelocityRamp.input.set(clampedVel.toDouble())
        bowPressureRamp.input.set(clampedPress.toDouble())
    }

    fun selectInstrumentSize(name: String) {
        when (name) {
            "Violin" -> {
                updateBodySize(1.0f, "Violin")
                updateBrightness(0.60f)
                baseMidiNote = 60 // C4
                updateFrequency(AudioMath.pitchToFrequency(62.0).toFloat(), 62) // D4
            }
            "Viola" -> {
                updateBodySize(1.25f, "Viola")
                updateBrightness(0.55f)
                baseMidiNote = 48 // C3
                updateFrequency(AudioMath.pitchToFrequency(57.0).toFloat(), 57) // A3
            }
            "Cello" -> {
                updateBodySize(2.5f, "Cello")
                updateBrightness(0.58f)
                baseMidiNote = 36 // C2
                updateFrequency(AudioMath.pitchToFrequency(48.0).toFloat(), 48) // C3
            }
        }
    }

    /**
     * Pluck the string, briefly pulsing fingerDamping first so any ringing vibration
     * is damped like a finger touching the string right before the pluck releases.
     */
    fun pluck(freq: Double = frequencyHz.toDouble()) {
        val frameRateLocal = synth.frameRate.toDouble()
        val preDampFrames = (PRE_DAMP_SECONDS * frameRateLocal).toInt().coerceAtLeast(1)

        // Finger damping pulse: 1.0 during contact, returning cleanly to 0.0 on the last frame.
        val dampData = FloatArray(preDampFrames + 1) { n ->
            if (n < preDampFrames) 0.9f else 0.0f
        }

        // Comb-filtered Hann-windowed noise burst delayed by preDampFrames.
        val period = (frameRateLocal / freq).toInt().coerceAtLeast(1)
        val burstLength = (0.002 * frameRateLocal).toInt().coerceIn(1, period)
        val noise = FloatArray(burstLength) { n ->
            val window = 0.5 - (0.5 * cos(2.0 * PI * (n + 1) / (burstLength + 1)))
            ((Random.nextFloat() - 0.5f) * window).toFloat()
        }
        val combDelay = (bowPosition * period).toInt().coerceAtLeast(1)
        val rawBurst = FloatArray(burstLength + combDelay + (period / 2)) { n ->
            val direct = if (n < burstLength) noise[n] else 0.0f
            val delayedIndex = n - combDelay
            val delayed = if (delayedIndex in 0 until burstLength) noise[delayedIndex] else 0.0f
            direct - delayed
        }
        val softener = OnePoleLowPass()
        softener.setCutoff(freq * 16.0, frameRateLocal)
        var peak = 0.0f
        for (n in rawBurst.indices) {
            rawBurst[n] = softener.process(rawBurst[n])
            peak = maxOf(peak, abs(rawBurst[n]))
        }
        val burstData = FloatArray(preDampFrames + rawBurst.size)
        if (peak > 0.0f) {
            val scale = PLUCK_PEAK / peak
            for (n in rawBurst.indices) {
                burstData[preDampFrames + n] = rawBurst[n] * scale
            }
        }

        val dampSample = FloatSample(dampData)
        val burstSample = FloatSample(burstData)
        synth.queueCommand {
            bowedString.isEnabled = true
            dampReader.dataQueue.queue(dampSample)
            pluckReader.dataQueue.queue(burstSample)
        }
    }

    override fun start(): AudioResult = ksynAudioBridge.start()

    override fun stop() = ksynAudioBridge.stop()

    override fun getScopeProbe(): ScopeProbe = scope

    companion object {
        private const val PRE_DAMP_SECONDS = 0.008
        private const val PLUCK_PEAK = 0.55f
        const val MAX_BOW_PRESSURE = 3.0f
    }
}

internal fun roundToPlaces(value: Double, places: Int): Double {
    var scale = 1.0
    repeat(places) { scale *= 10.0 }
    return round(value * scale) / scale
}

@Composable
private fun ReactiveSlider(
    name: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    isExponential: Boolean = false,
    onFinished: () -> Unit = {},
    onValueChange: (Float) -> Unit,
) {
    val min = range.start.toDouble()
    val max = range.endInclusive.toDouble()
    val position = if (isExponential) {
        (ln(value.coerceIn(range.start, range.endInclusive) / min) / ln(max / min)).toFloat()
    } else {
        ((value - min) / (max - min)).toFloat()
    }
    Row(
        modifier = Modifier.padding(horizontal = 8.dp).fillMaxWidth().height(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$name:", modifier = Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall)
        Slider(
            value = position.coerceIn(0.0f, 1.0f),
            onValueChange = { newPos ->
                val newValue = if (isExponential) {
                    min * exp(newPos * ln(max / min))
                } else {
                    min + (newPos * (max - min))
                }
                onValueChange(newValue.toFloat())
            },
            onValueChangeFinished = onFinished,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text(
            roundToPlaces(value.toDouble(), 2).toString(),
            modifier = Modifier.width(60.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private const val PRESSURE_TAPER_K = 3.2f
private val PRESSURE_TAPER_NORM = exp(PRESSURE_TAPER_K) - 1.0f

private fun mapYToPressure(yNorm: Float): Float {
    val y = yNorm.coerceIn(0.0f, 1.0f)
    return BowedStringPlayer.MAX_BOW_PRESSURE * ((exp(PRESSURE_TAPER_K * y) - 1.0f) / PRESSURE_TAPER_NORM)
}

@Composable
private fun XYBowPad(
    bowVelocity: Float,
    bowPressure: Float,
    onBowChange: (velocity: Float, pressure: Float) -> Unit,
    onPadPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isPressed by remember { mutableStateOf(false) }
    var pointerX by remember { mutableFloatStateOf(0.5f) }
    var pointerY by remember { mutableFloatStateOf(0.0f) }
    var targetVelocity by remember { mutableFloatStateOf(0.0f) }
    var smoothedVelocity by remember { mutableFloatStateOf(0.0f) }
    var activePressure by remember { mutableFloatStateOf(0.0f) }
    var lastMoveMark by remember { mutableStateOf(TimeSource.Monotonic.markNow()) }

    // Decay velocity cleanly to 0 if the pointer pauses while pressed, and smooth updates.
    LaunchedEffect(isPressed) {
        if (!isPressed) {
            targetVelocity = 0.0f
            smoothedVelocity = 0.0f
            activePressure = 0.0f
            onBowChange(0.0f, 0.0f)
            return@LaunchedEffect
        }
        while (isPressed) {
            delay(16)
            if (lastMoveMark.elapsedNow().inWholeMilliseconds > 45L) {
                targetVelocity = 0.0f
            }
            smoothedVelocity += 0.35f * (targetVelocity - smoothedVelocity)
            if (abs(smoothedVelocity) < 0.005f && targetVelocity == 0.0f) {
                smoothedVelocity = 0.0f
            }
            onBowChange(smoothedVelocity, activePressure)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(190.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline)
            .background(Color(0xFF141820))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onPadPress()
                    isPressed = true
                    var lastX = down.position.x
                    var lastTime = down.uptimeMillis
                    val width = size.width.toFloat().coerceAtLeast(1.0f)
                    val height = size.height.toFloat().coerceAtLeast(1.0f)

                    pointerX = (down.position.x / width).coerceIn(0.0f, 1.0f)
                    pointerY = (down.position.y / height).coerceIn(0.0f, 1.0f)
                    activePressure = mapYToPressure(pointerY)
                    targetVelocity = 0.0f
                    lastMoveMark = TimeSource.Monotonic.markNow()
                    onBowChange(smoothedVelocity, activePressure)

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) {
                            break
                        }
                        val dtSeconds = ((change.uptimeMillis - lastTime).coerceAtLeast(1L)) / 1000.0f
                        val dxNorm = (change.position.x - lastX) / width
                        // Moving across the full pad width in ~0.45s reaches full bowVelocity.
                        val instantVel = (dxNorm / dtSeconds) * 0.45f
                        targetVelocity = instantVel.coerceIn(-1.0f, 1.0f)
                        lastMoveMark = TimeSource.Monotonic.markNow()

                        pointerX = (change.position.x / width).coerceIn(0.0f, 1.0f)
                        pointerY = (change.position.y / height).coerceIn(0.0f, 1.0f)
                        activePressure = mapYToPressure(pointerY)

                        lastX = change.position.x
                        lastTime = change.uptimeMillis
                        change.consume()
                    }
                    isPressed = false
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // Center vertical crosshair & horizontal thirds.
            drawLine(
                color = Color(0x33FFFFFF),
                start = Offset(w * 0.5f, 0f),
                end = Offset(w * 0.5f, h),
                strokeWidth = 1f,
            )
            for (frac in listOf(0.25f, 0.5f, 0.75f)) {
                drawLine(
                    color = Color(0x22FFFFFF),
                    start = Offset(0f, h * frac),
                    end = Offset(w, h * frac),
                    strokeWidth = 1f,
                )
            }

            // Velocity indicator bar along the center line.
            val barHalf = (w * 0.4f) * bowVelocity
            drawLine(
                color = if (bowVelocity >= 0f) Color(0xFF4FC3F7) else Color(0xFFFFB74D),
                start = Offset(w * 0.5f, h - 10f),
                end = Offset((w * 0.5f) + barHalf, h - 10f),
                strokeWidth = 6f,
            )

            if (isPressed) {
                val cx = pointerX * w
                val cy = pointerY * h
                val normalizedPress = (bowPressure / BowedStringPlayer.MAX_BOW_PRESSURE).coerceIn(0.0f, 1.0f)
                drawCircle(
                    color = if (bowPressure > 1.0f) Color(0x55FF7043) else Color(0x444FC3F7),
                    radius = 12f + (28f * normalizedPress),
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = if (bowPressure > 1.0f) Color(0xFFFF8A65) else Color(0xFF81D4FA),
                    radius = 8f,
                    center = Offset(cx, cy),
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Top: Pressure 0 (Bow Off) -> Mid: 0.5 -> Bottom: 3.0 (Scratch)", color = Color(0xAAFFFFFF), style = MaterialTheme.typography.labelSmall)
                Text(
                    "Vel: ${roundToPlaces(bowVelocity.toDouble(), 2)} | Press: ${roundToPlaces(bowPressure.toDouble(), 2)}",
                    color = Color(0xFF81D4FA),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Text(
                "Drag Left/Right = Bow Velocity (hold still to damp, release to ring)  |  Down = Pressure",
                color = Color(0x88FFFFFF),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Keys for playing notes from an ASCII keyboard, starting at C and going up by semitones. */
internal val KEYBOARD_KEY_LIST = listOf(
    Key.Z, Key.S, Key.X, Key.D, Key.C, Key.V, Key.G, Key.B,
    Key.H, Key.N, Key.J, Key.M, Key.Comma, Key.L, Key.Period, Key.Semicolon, Key.Slash,
)

class BowedStringScreen : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val player = remember { BowedStringPlayer() }
        val focusRequester = remember { FocusRequester() }
        val keyboardMap = "zsxdcvgbhnjm,l.;/"
        val activeKeys = remember { mutableSetOf<Int>() }

        var pitchText by remember { mutableStateOf("Detected: -") }
        var isConfident by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }

        LaunchedEffect(player) {
            while (true) {
                delay(100)
                val confidence = player.pitchDetector.confidence.value.toDouble()
                isConfident = confidence > 0.5
                if (isConfident) {
                    val period = player.pitchDetector.period.value.toDouble().coerceAtLeast(1.0)
                    val detected = player.synth.frameRate / period
                    val cents = 1200.0 * log2(detected / player.frequencyHz)
                    pitchText = "Detected: ${roundToPlaces(detected, 1)} Hz (${roundToPlaces(cents, 1)} cents, conf ${roundToPlaces(confidence, 2)})"
                }
            }
        }

        val triggerNote: (Int) -> Unit = { midiNote ->
            val freq = AudioMath.pitchToFrequency(midiNote.toDouble()).toFloat()
            player.updateFrequency(freq, midiNote)
            if (player.pizzicatoEnabled) {
                player.pluck(freq.toDouble())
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
                        var idx = KEYBOARD_KEY_LIST.indexOf(event.key)
                        if (idx == -1) {
                            val ch = event.utf16CodePoint.toChar().lowercaseChar()
                            idx = keyboardMap.indexOf(ch)
                        }
                        if (idx != -1) {
                            when (event.type) {
                                KeyEventType.KeyDown -> {
                                    if (activeKeys.add(idx)) {
                                        triggerNote(player.baseMidiNote + idx)
                                    }
                                    true
                                }
                                KeyEventType.KeyUp -> {
                                    activeKeys.remove(idx)
                                    true
                                }
                                else -> false
                            }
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
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = { navigator.pop() }) {
                        Text("Go Back")
                    }
                    Text("Bowed String + Modal Body", style = MaterialTheme.typography.titleMedium)
                    val noteLabel = player.activeNote?.let { formatMidiNote(it) } ?: "-"
                    Text(
                        "$noteLabel (${roundToPlaces(player.frequencyHz.toDouble(), 1)} Hz)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Body size quick presets + Pizzicato controls.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (preset in listOf("Violin", "Viola", "Cello")) {
                        val selected = player.activeSizePreset == preset
                        Button(
                            onClick = {
                                player.selectInstrumentSize(preset)
                                focusRequester.requestFocus()
                            },
                            colors = if (selected) {
                                ButtonDefaults.buttonColors()
                            } else {
                                ButtonDefaults.outlinedButtonColors()
                            },
                        ) {
                            Text(preset)
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    Checkbox(
                        checked = player.pizzicatoEnabled,
                        onCheckedChange = {
                            player.pizzicatoEnabled = it
                            focusRequester.requestFocus()
                        },
                    )
                    Text("Pizzicato (keys pluck)")
                    Spacer(modifier = Modifier.width(6.dp))
                    Button(onClick = {
                        player.pluck()
                        focusRequester.requestFocus()
                    }) {
                        Text("Pluck")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                XYBowPad(
                    bowVelocity = player.currentBowVelocity,
                    bowPressure = player.currentBowPressure,
                    onBowChange = { v, p -> player.setBow(v, p) },
                    onPadPress = { focusRequester.requestFocus() },
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Octave + ASCII key hint.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "Keys: z s x d c v g b h n j m , l . ; /  (Base: ${formatMidiNote(player.baseMidiNote)})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = {
                            player.baseMidiNote = (player.baseMidiNote - 12).coerceAtLeast(24)
                            focusRequester.requestFocus()
                        }) { Text("Oct -") }
                        Button(onClick = {
                            player.baseMidiNote = (player.baseMidiNote + 12).coerceAtMost(72)
                            focusRequester.requestFocus()
                        }) { Text("Oct +") }
                    }
                }

                val refocus: () -> Unit = { focusRequester.requestFocus() }
                ReactiveSlider("Frequency", player.frequencyHz, 45.0f..1200.0f, isExponential = true, onFinished = refocus) {
                    player.updateFrequency(it)
                }
                ReactiveSlider("Bow Position", player.bowPosition, 0.04f..0.48f, onFinished = refocus) {
                    player.updateBowPosition(it)
                }
                ReactiveSlider("Decay", player.decay, 0.1f..10.0f, isExponential = true, onFinished = refocus) {
                    player.updateDecay(it)
                }
                ReactiveSlider("Brightness", player.brightness, 0.0f..1.0f, onFinished = refocus) {
                    player.updateBrightness(it)
                }
                ReactiveSlider("Body Size", player.bodySize, 0.5f..3.0f, onFinished = refocus) {
                    player.updateBodySize(it)
                }
                ReactiveSlider("Resonance", player.resonance, 0.2f..3.0f, onFinished = refocus) {
                    player.updateResonance(it)
                }
                ReactiveSlider("Body Mix", player.bodyMix, 0.0f..1.0f, onFinished = refocus) {
                    player.updateBodyMix(it)
                }

                Text(
                    pitchText,
                    color = if (isConfident) MaterialTheme.colorScheme.primary else Color.Gray,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp),
                )

                BlackWhiteKeyboard(
                    modifier = Modifier.fillMaxWidth().height(100.dp),
                    startingNote = player.baseMidiNote,
                    numNotes = 17,
                    onKeyDown = { note ->
                        triggerNote(note)
                        focusRequester.requestFocus()
                    },
                    onKeyUp = { },
                )

                Oscilloscope(
                    probe = player.scope,
                    modifier = Modifier.fillMaxWidth().height(150.dp).padding(top = 4.dp),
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
