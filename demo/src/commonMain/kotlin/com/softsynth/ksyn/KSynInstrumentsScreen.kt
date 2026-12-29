package com.softsynth.ksyn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.softsynth.audiobridge.AudioResult
import com.softsynth.ksyn.compose.BlackWhiteKeyboard
import com.softsynth.ksyn.compose.UnitGeneratorFaders
import com.softsynth.ksyn.instruments.KSynInstrumentLibrary
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.LineOut
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.VoiceDescription
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.math.AudioMath

class KSynInstrumentsPlayer : KSynPlayable() {
    val ksynAudioBridge: KSynAudioBridge
    val synth = KSyn.createSynthesizer()
    val lineOut = LineOut()
    val numVoices = 8 // enough for the notes of a piano to overlap

    var polyphonicInstrument: PolyphonicInstrument? = null

    var activeInstrumentIndex by mutableStateOf(0)
    var activeArticulation by mutableStateOf(Articulation.NORMAL)
    var baseMidiNote by mutableIntStateOf(48)

    /** Number of times that the synthesizer has finished changing the preset. */
    var appliedPresetCount by mutableIntStateOf(0)
        private set
    
    // Store the selected preset index for each voice so it isn't lost when switching instruments
    val activePresetIndices = mutableStateListOf<Int>().apply {
        repeat(KSynInstrumentLibrary.voiceDescriptions.size) { add(0) }
    }

    var activePresetIndex: Int
        get() = activePresetIndices[activeInstrumentIndex]
        set(value) {
            activePresetIndices[activeInstrumentIndex] = value
        }

    val activeVoiceDesc: VoiceDescription
        get() = KSynInstrumentLibrary.voiceDescriptions[activeInstrumentIndex]

//    val activeVoice: PitchedVoice
//        get() = voices?.get(0) ?: throw IllegalStateException("Voices not initialized")

    init {
        ksynAudioBridge = KSynAudioBridge(synth)
        synth.add(lineOut)
        updateRouting()
        lineOut.start()
    }

    fun updateRouting() {
        // Disconnect and remove previous PolyphonicInstrument from the synth
        val previousInstrument = polyphonicInstrument
        if (previousInstrument != null) {
            previousInstrument.getOutputPort().disconnectAll()
            synth.remove(previousInstrument)
        }

        // Create a new PolyphonicInstrument from the VoiceDescription
        val instrument = activeVoiceDesc.createPolyphonicInstrument(synth, numVoices)
        synth.add(instrument)
        polyphonicInstrument = instrument
        applyPreset()

        val outputPort = instrument.getOutputPort()
        val numParts = outputPort.numParts
        if (numParts == 1) {
            // Mono: Connect output 0 to both left and right
            outputPort.connect(0, lineOut.input, 0)
            outputPort.connect(0, lineOut.input, 1)
        } else if (numParts >= 2) {
            // Stereo (or more): Connect output 0 to left, output 1 to right
            outputPort.connect(0, lineOut.input, 0)
            outputPort.connect(1, lineOut.input, 1)
        }
    }

    /**
     * Use the active preset. The ports do not change until the synthesizer runs the command,
     * so [appliedPresetCount] tells the faders when to read the new values.
     */
    fun applyPreset() {
        val instrument = polyphonicInstrument ?: return
        val presetIndex = activePresetIndex
        synth.queueCommand {
            instrument.usePreset(presetIndex)
            appliedPresetCount++
        }
    }

    // Playable Methods
    override fun start(): AudioResult {
        return ksynAudioBridge.start()
    }

    override fun stop() {
        ksynAudioBridge.stop()
    }
}

class KSynInstrumentsScreen : Screen {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val player = remember { KSynInstrumentsPlayer() }
        var isPlaying by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            if (player.start() == AudioResult.OK) isPlaying = true
        }

        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp)
            ) {
                Button(onClick = { navigator.pop() }) {
                    Text("Go Back")
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Voice Selection Menus
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Select Instrument", style = MaterialTheme.typography.titleMedium)
                        var voiceMenuExpanded by remember { mutableStateOf(false) }
                        
                        ExposedDropdownMenuBox(
                            expanded = voiceMenuExpanded,
                            onExpandedChange = { voiceMenuExpanded = !voiceMenuExpanded }
                        ) {
                            TextField(
                                readOnly = true,
                                value = player.activeVoiceDesc.name,
                                onValueChange = {},
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = voiceMenuExpanded) },
                                colors = ExposedDropdownMenuDefaults.textFieldColors(),
                                modifier = Modifier.menuAnchor().fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = voiceMenuExpanded,
                                onDismissRequest = { voiceMenuExpanded = false }
                            ) {
                                KSynInstrumentLibrary.voiceDescriptions.forEachIndexed { index, desc ->
                                    DropdownMenuItem(
                                        text = { Text(desc.name) },
                                        onClick = {
                                            player.activeInstrumentIndex = index
                                            // Do NOT reset player.activePresetIndex = 0 here. 
                                            // We want to preserve the preset the instrument is already in.
                                            player.updateRouting()
                                            voiceMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text("Select Preset", style = MaterialTheme.typography.titleMedium)
                        var presetMenuExpanded by remember { mutableStateOf(false) }
                        val presetNames = player.activeVoiceDesc.presetNames
                        val currentPresetName = if (presetNames.isNotEmpty() && player.activePresetIndex < presetNames.size) {
                            presetNames[player.activePresetIndex]
                        } else {
                            "Preset ${player.activePresetIndex}"
                        }
                        
                        ExposedDropdownMenuBox(
                            expanded = presetMenuExpanded,
                            onExpandedChange = { presetMenuExpanded = !presetMenuExpanded }
                        ) {
                            TextField(
                                readOnly = true,
                                value = currentPresetName,
                                onValueChange = {},
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                                colors = ExposedDropdownMenuDefaults.textFieldColors(),
                                modifier = Modifier.menuAnchor().fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = presetMenuExpanded,
                                onDismissRequest = { presetMenuExpanded = false }
                            ) {
                                presetNames.forEachIndexed { index, name ->
                                    DropdownMenuItem(
                                        text = { Text(name) },
                                        onClick = {
                                            player.activePresetIndex = index
                                            player.applyPreset()
                                            presetMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                        Text("Articulation", style = MaterialTheme.typography.titleMedium)
                        var articulationMenuExpanded by remember { mutableStateOf(false) }

                        ExposedDropdownMenuBox(
                            expanded = articulationMenuExpanded,
                            onExpandedChange = { articulationMenuExpanded = !articulationMenuExpanded }
                        ) {
                            TextField(
                                readOnly = true,
                                value = player.activeArticulation.displayName,
                                onValueChange = {},
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = articulationMenuExpanded) },
                                colors = ExposedDropdownMenuDefaults.textFieldColors(),
                                modifier = Modifier.menuAnchor().fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = articulationMenuExpanded,
                                onDismissRequest = { articulationMenuExpanded = false }
                            ) {
                                Articulation.entries.forEach { articulation ->
                                    DropdownMenuItem(
                                        text = { Text(articulation.displayName) },
                                        onClick = {
                                            player.activeArticulation = articulation
                                            articulationMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                val tags = player.activeVoiceDesc.getTags(player.activePresetIndex)
                if (tags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Tags:", style = MaterialTheme.typography.bodySmall)
                        for (tag in tags) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val octave = (player.baseMidiNote / 12) - 1
                    Button(onClick = {
                        player.baseMidiNote = (player.baseMidiNote - 12).coerceAtLeast(12)
                    }) { Text("Oct -") }
                    Text(
                        "Base: C$octave (MIDI ${player.baseMidiNote})",
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = {
                        player.baseMidiNote = (player.baseMidiNote + 12).coerceAtMost(72)
                    }) { Text("Oct +") }
                }

                // Keyboard Input
                BlackWhiteKeyboard(
                    modifier = Modifier
                        .widthIn(min = 300.dp, max = 800.dp)
                        .heightIn(min = 80.dp, max = 200.dp)
                        .align(Alignment.CenterHorizontally),
                    startingNote = player.baseMidiNote,
                    onKeyDown = { noteNumber ->
                        player.polyphonicInstrument?.noteOn(
                            noteNumber,
                            pitch = noteNumber.toDouble(),
                            amplitude = 0.5,
                            timeStamp = TimeStamp(player.synth.currentTime),
                            articulation = player.activeArticulation
                        )
                    },
                    onKeyUp = { noteNumber ->
                        player.polyphonicInstrument?.noteOff(noteNumber,
                            timeStamp = TimeStamp(player.synth.currentTime)
                        )
                    },
                    numNotes = 25
                )

                Spacer(modifier = Modifier.height(16.dp))
                
                // Active Voice Faders
                // Wrap in a Column/Box that limits size or allows scrolling natively if preferred.
                // Using weight to let the faders take available remaining vertical space while keeping the keyboard visible.
                Box(modifier = Modifier.weight(1f)) {
                    val activeGenerator = player.polyphonicInstrument
                    if (activeGenerator != null) {
                        UnitGeneratorFaders(
                            unitGenerator = activeGenerator.getUnitGenerator(),
                            presetKey = player.appliedPresetCount,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                player.stop()
            }
        }
    }
}
