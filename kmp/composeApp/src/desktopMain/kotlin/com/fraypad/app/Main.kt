package com.fraypad.app

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Fraypad",
        state = rememberWindowState(width = 900.dp, height = 500.dp),
    ) {
        App()
    }
}
