package com.fraypad.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import kotlin.test.Test

/**
 * Offscreen Compose Desktop screenshot generator for README assets.
 *
 * Run with:
 *   ./gradlew -p kmp :composeApp:desktopTest -Dfraypad.generateScreenshots=true --tests com.fraypad.app.ScreenshotGeneratorTest
 */
class ScreenshotGeneratorTest {
    private class DummyPlatform : PlatformServices {
        override fun openUdpSocket(): UdpSocketHandle = error("unused")
        override fun createSignal(): ThreadSignal = object : ThreadSignal {
            override fun signal() {}
            override fun awaitMs(timeoutMs: Long) {}
        }
        override fun rumble(strong: Int, weak: Int, durationMs: Int) {}
        override fun hapticTap(durationMs: Int) {}
        override fun setLowLatencyWifi(enabled: Boolean) {}
        override fun loadSetting(key: String): String? = null
        override fun saveSetting(key: String, value: String) {}
        override fun copyToClipboard(text: String) {}
        override fun readFromClipboard(): String? = null
        override fun currentTimeMs(): Long = 0L
        override fun spawnDaemon(name: String, block: () -> Unit) {}
        override fun sleepMs(ms: Long) {}
        override fun setGyroListener(listener: ((x: Float, y: Float) -> Unit)?) {}
        override fun setGyroConfig(sensitivityX: Float, sensitivityY: Float, style: GyroStyle) {}
        override fun calibrateGyro() {}
        override fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?) {}
        override fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit) {}
        override fun importJsonFile(onResult: (String?) -> Unit) {}
    }

    private fun renderPng(outPath: String, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(
            width = 1600,
            height = 720,
            density = Density(2f),
            content = content,
        )
        try {
            scene.render()
            val image: Image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG) ?: error("Failed to encode PNG")
            File(outPath).apply {
                parentFile?.mkdirs()
                writeBytes(data.bytes)
            }
        } finally {
            scene.close()
        }
    }

    @Composable
    private fun Pill(text: String) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF1E2430))
                .border(1.dp, Color(0xFF3A4458), RoundedCornerShape(7.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            BasicText(
                text = text,
                style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 12.sp, fontWeight = FontWeight.Medium),
            )
        }
    }

    @Test
    fun generateScreenshots() {
        if (System.getProperty("fraypad.generateScreenshots") != "true") return

        val platform = DummyPlatform()
        val client = FraypadClient(platform)
        val units = LayoutDefaults.createDefaultUnits()

        val rootDir = File("..").canonicalFile.let {
            if (File(it, "assets").exists()) it else File("../..").canonicalFile
        }
        val assetsDir = File(rootDir, "assets")

        renderPng(File(assetsDir, "pad-view.png").absolutePath) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        GamepadCanvas(
                            client = client,
                            platform = platform,
                            units = units,
                            digitalTriggers = false,
                            floatingLeftStick = true,
                            axialDeadzone = false,
                            layoutEditing = false,
                            resetToken = 0,
                            onLayoutChanged = {},
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xE611141C))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BasicText(
                            text = "Connected (P1) • 1 ms",
                            style = TextStyle(color = Color(0xFF66FF80), fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            modifier = Modifier.weight(1f),
                        )
                        Pill("Layout")
                        Pill("KBM")
                        Pill("Server")
                    }
                }
            }
        }

        renderPng(File(assetsDir, "keyboard-view.png").absolutePath) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        KbmView(
                            client = client,
                            platform = platform,
                            invertScroll = false,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xE611141C))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BasicText(
                            text = "Connected (P1) • 1 ms",
                            style = TextStyle(color = Color(0xFF66FF80), fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            modifier = Modifier.weight(1f),
                        )
                        Pill("Pad")
                        Pill("Server")
                    }
                }
            }
        }
    }
}
