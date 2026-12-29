/*
 * Copyright 2025 Phil Burk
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

// IMPORTS: These look like Android, but they are the Multiplatform versions
// provided by the JetBrains Compose Multiplatform Gradle plugin.

// IMPORTS: Voyager (Multiplatform Navigation)
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow

// 1. The Home Screen
class HomeScreen : Screen {

    @Composable
    override fun Content() {
        // LocalNavigator is a "CompositionLocal" provided by Voyager.
        // It works on iOS, Web, Desktop, and Android equally.
        val navigator = LocalNavigator.currentOrThrow

        Scaffold { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Button(
                    onClick = { navigator.push(TestAudioBridge()) }
                ) { Text("Test Audio Bridge") }
                Button(
                    onClick = { navigator.push(PlaySawtooth()) }
                ) { Text("Play Sawtooth") }
                Button(
                    onClick = { navigator.push(PlayWhiteNoise()) }
                ) { Text("Play WhiteNoise") }
                Button(
                    onClick = { navigator.push(PlaySampleScreen()) }
                ) { Text("Play Sample") }
                Button(
                    onClick = { navigator.push(PlayEnvelopeScreen()) }
                ) { Text("Play Envelope") }
                
                Button(
                    onClick = { navigator.push(FilterLab()) }
                ) { Text("Filter Lab") }
                Button(
                    onClick = { navigator.push(GrainFarmScreen()) }
                ) { Text("Grain Farm Demo") }
                Button(
                    onClick = { navigator.push(SampleScrubberScreen()) }
                ) { Text("Sample Scrubber") }
                Button(
                    onClick = { navigator.push(KSynInstrumentsScreen()) }
                ) { Text("Instruments Library") }
                Button(
                    onClick = { navigator.push(RhythmPatternScreen()) }
                ) { Text("Rhythm Pattern") }

                Button(
                    onClick = { navigator.push(ChebyshevSongScreen()) }
                ) { Text("Chebyshev Song") }
                Button(
                    onClick = { navigator.push(PluckedStringScreen()) }
                ) { Text("Plucked String") }
                Button(
                    onClick = { navigator.push(BowedStringScreen()) }
                ) { Text("Bowed String") }
                Button(
                    onClick = { navigator.push(ReedScreen()) }
                ) { Text("Reed") }
                Button(
                    onClick = { navigator.push(FullDuplexScreen()) }
                ) { Text("Full Duplex") }
            }
        }
    }
}
