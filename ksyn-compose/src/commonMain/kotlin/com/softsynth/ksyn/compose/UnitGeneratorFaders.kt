package com.softsynth.ksyn.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.unitgen.UnitGenerator

/**
 * A generic Composable that inspects a UnitGenerator and automatically
 * generates a PortFader for every UnitInputPort it has.
 */
@Composable
fun UnitGeneratorFaders(
    unitGenerator: UnitGenerator,
    presetKey: Int = 0,
    modifier: Modifier = Modifier.Companion
) {
    Column(modifier = modifier) {
        // Retrieve all UnitPorts from the UnitGenerator
        for (port in unitGenerator.getPorts()) {
            // Generate faders for unconnected Input ports, or connected Input ports that
            // add their set() value to the connected signal (isValueAdded = true).
            if (port is UnitInputPort && (!port.isConnected() || port.isValueAdded)) {
                // Minimum and Maximum properties are stored as AudioSamples, we cast them to Float
                val minValue = port.minimum.toFloat()
                val maxValue = port.maximum.toFloat()

                // Use exponential taper if the minimum bound is strictly greater than 0
                val isExponential = minValue > 0f

                // Add the fader, and include presetKey so switching presets recreates the faders
                // and pulls initial values from the ports again.
                key(unitGenerator, port.name, presetKey) {
                    PortFader(
                        port = port,
                        minValue = minValue,
                        maxValue = maxValue,
                        isExponential = isExponential,
                        name = port.name
                    )
                }
            }
        }
    }
}