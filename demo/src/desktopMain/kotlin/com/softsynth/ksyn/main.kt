package com.softsynth.ksyn

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(width = 1024.dp, height = 900.dp),
        title = "ksyn",
    ) {
        App()
    }
}