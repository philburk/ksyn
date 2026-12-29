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

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.softsynth.audiobridge.AudioResult
import com.softsynth.ksyn.compose.UnitGeneratorFaders
import com.softsynth.ksyn.unitgen.LineOut
import kotlin.math.roundToInt

class RhythmPatternPlayer : KSynPlayable() {
    private val synth = KSyn.createSynthesizer()
    private val audio = KSynAudioBridge(synth)
    private val lineOut = LineOut()
    val pattern: RhythmPattern

    init {
        synth.add(lineOut)
        pattern = RhythmPattern(synth, lineOut.input)
        lineOut.start()
    }

    override fun start(): AudioResult = audio.start()

    override fun stop() {
        pattern.sequencer.stop()
        audio.stop()
    }
}

/** Drum machine. Each row of the grid is a drum and each column is a 16th note. */
class RhythmPatternScreen : Screen {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val player = remember { RhythmPatternPlayer() }
        val pattern = player.pattern
        var editedRow by remember { mutableStateOf<RhythmRow?>(null) }
        var isAudioFailed by remember { mutableStateOf(false) }

        // The audio keeps running when the pattern is stopped, so that the drums can ring.
        LaunchedEffect(Unit) {
            isAudioFailed = player.start() != AudioResult.OK
        }
        DisposableEffect(Unit) {
            onDispose { player.stop() }
        }

        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Button(onClick = { navigator.pop() }) { Text("Go Back") }
                Text("Rhythm Pattern", style = MaterialTheme.typography.titleLarge)
                if (isAudioFailed) {
                    Text("Could not open the audio device.", color = MaterialTheme.colorScheme.error)
                }
                TransportControls(pattern)
                PatternGrid(pattern, onEdit = { editedRow = it })
            }
        }

        editedRow?.let { row -> EditDialog(row, onDismiss = { editedRow = null }) }
    }
}

/** The tempo moves to a second line if there is not enough room for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransportControls(pattern: RhythmPattern) {
    val sequencer = pattern.sequencer
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = { if (sequencer.isRunning) sequencer.stop() else sequencer.start() },
            modifier = Modifier.width(96.dp),
        ) {
            Text(if (sequencer.isRunning) "Stop" else "Start")
        }
        OutlinedButton(onClick = { pattern.clear() }) { Text("Clear All") }
        TempoControl(sequencer, modifier = Modifier.widthIn(max = 480.dp))
    }
}

@Composable
private fun TempoControl(sequencer: StepSequencer, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TempoButton("-", "Slower") { sequencer.tempo-- }
        Slider(
            value = sequencer.tempo.toFloat(),
            onValueChange = { sequencer.tempo = it.roundToInt() },
            valueRange = StepSequencer.MIN_TEMPO.toFloat()..StepSequencer.MAX_TEMPO.toFloat(),
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Tempo" },
        )
        TempoButton("+", "Faster") { sequencer.tempo++ }
        Text("${sequencer.tempo} BPM", maxLines = 1, modifier = Modifier.width(72.dp))
    }
}

@Composable
private fun TempoButton(text: String, description: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.width(40.dp).semantics { contentDescription = description },
    ) {
        Text(text)
    }
}

/** The names stay in place while the steps scroll sideways, if there is not enough room for them. */
@Composable
private fun PatternGrid(pattern: RhythmPattern, onEdit: (RhythmRow) -> Unit) {
    Row {
        Column(modifier = Modifier.width(LABEL_WIDTH)) {
            Spacer(Modifier.height(HEADER_HEIGHT))
            pattern.rows.forEachIndexed { index, row -> RowLabel(row, rowColorsAt(index), onEdit) }
        }
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val cellWidth = (maxWidth / RhythmPattern.NUM_STEPS).coerceIn(MIN_CELL_WIDTH, MAX_CELL_WIDTH)
            Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                BeatNumbers(cellWidth)
                pattern.rows.forEachIndexed { index, row ->
                    Row {
                        for (step in 0 until RhythmPattern.NUM_STEPS) {
                            StepCell(pattern.sequencer, row, rowColorsAt(index), step, cellWidth)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowLabel(row: RhythmRow, rowColors: RowColors, onEdit: (RhythmRow) -> Unit) {
    val name = row.rhythmInstrument.name
    Row(
        modifier = Modifier
            .height(ROW_HEIGHT)
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .background(rowColors.light, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = { onEdit(row) },
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.width(52.dp).height(30.dp).semantics { contentDescription = "Edit $name" },
        ) {
            Text("Edit", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun BeatNumbers(cellWidth: Dp) {
    Row(modifier = Modifier.height(HEADER_HEIGHT)) {
        for (beat in 0 until RhythmPattern.NUM_STEPS / StepSequencer.STEPS_PER_BEAT) {
            Text(
                "${beat + 1}",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.width(cellWidth * StepSequencer.STEPS_PER_BEAT).padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun StepCell(sequencer: StepSequencer, row: RhythmRow, rowColors: RowColors, step: Int, cellWidth: Dp) {
    val isOn = row.steps[step]
    val colors = MaterialTheme.colorScheme
    val isEvenBeat = (step / StepSequencer.STEPS_PER_BEAT) % 2 == 0
    val normalColor = when {
        isOn -> colors.primary
        isEvenBeat -> rowColors.light
        else -> rowColors.dark
    }
    val playingColor = if (isOn) colors.error else colors.inversePrimary
    val description = "${row.rhythmInstrument.name} step ${step + 1}"
    Box(
        modifier = Modifier
            .width(cellWidth)
            .height(ROW_HEIGHT)
            .padding(1.dp)
            .drawBehind {
                // The current step is only read here, so a new step just draws the grid again.
                val color = if (sequencer.currentStep == step) playingColor else normalColor
                drawRoundRect(color, cornerRadius = CornerRadius(4.dp.toPx()))
            }
            .toggleable(value = isOn, role = Role.Checkbox, onValueChange = { row.steps[step] = it })
            .semantics { contentDescription = description },
    )
}

/** Choose the drum for a row and adjust it. The pattern can keep playing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditDialog(row: RhythmRow, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 560.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Rhythm Instrument", style = MaterialTheme.typography.titleMedium)

                var isMenuOpen by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(expanded = isMenuOpen, onExpandedChange = { isMenuOpen = it }) {
                    TextField(
                        readOnly = true,
                        value = row.rhythmInstrument.name,
                        onValueChange = {},
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = isMenuOpen) },
                        colors = ExposedDropdownMenuDefaults.textFieldColors(),
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    )
                    ExposedDropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                        RhythmInstrument.ALL.forEachIndexed { index, choice ->
                            DropdownMenuItem(
                                text = { Text(choice.name) },
                                onClick = {
                                    row.useInstrument(index)
                                    isMenuOpen = false
                                },
                            )
                        }
                    }
                }

                Box(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    UnitGeneratorFaders(
                        unitGenerator = row.instrument.getUnitGenerator(),
                        presetKey = row.appliedPresetCount,
                    )
                }

                Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
}

/** Every other beat is a little darker. */
private class RowColors(val light: Color, val dark: Color)

private val GRAY_ROW = RowColors(Color(0xFFEAEAEA), Color(0xFFD8D8D8))
private val GREEN_ROW = RowColors(Color(0xFFD5EFD5), Color(0xFFBCE0BC))

/** Alternate the colors so that it is easy to follow a row across the grid. */
private fun rowColorsAt(index: Int): RowColors = if (index % 2 == 0) GRAY_ROW else GREEN_ROW

private val LABEL_WIDTH = 168.dp
private val HEADER_HEIGHT = 20.dp
private val ROW_HEIGHT = 40.dp
private val MIN_CELL_WIDTH = 22.dp
private val MAX_CELL_WIDTH = 40.dp
