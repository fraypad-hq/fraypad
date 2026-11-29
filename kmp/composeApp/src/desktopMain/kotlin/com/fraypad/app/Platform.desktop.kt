package com.fraypad.app

import androidx.compose.ui.Modifier
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.util.prefs.Preferences

class DesktopPlatformServices : PlatformServices {
    private val prefs = Preferences.userNodeForPackage(DesktopPlatformServices::class.java)

    override fun openUdpSocket(): UdpSocketHandle = JvmUdpSocket()

    override fun broadcastAddresses(): List<String> = jvmBroadcastAddresses()

    override fun createSignal(): ThreadSignal = createJvmSignal()

    override fun rumble(strong: Int, weak: Int, durationMs: Int) = Unit
    override fun hapticTap(durationMs: Int) = Unit
    override fun setLowLatencyWifi(enabled: Boolean) = Unit
    override fun loadSetting(key: String): String? = prefs.get(key, null)
    override fun saveSetting(key: String, value: String) = prefs.put(key, value)

    override fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    override fun readFromClipboard(): String? = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()

    override fun currentTimeMs(): Long = jvmCurrentTimeMs()

    override fun spawnDaemon(name: String, block: () -> Unit) = jvmSpawnDaemon(name, block)

    override fun sleepMs(ms: Long) = jvmSleepMs(ms)

    override fun setGyroListener(listener: ((x: Float, y: Float) -> Unit)?) = Unit
    override fun setGyroConfig(sensitivityX: Float, sensitivityY: Float, style: GyroStyle) = Unit
    override fun calibrateGyro() = Unit
    override fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?) = Unit

    override fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit) {
        val ok = runCatching {
            val dlg = FileDialog(null as Frame?, "Export Fraypad Layout", FileDialog.SAVE)
            dlg.file = suggestedName
            dlg.isVisible = true
            val dir = dlg.directory ?: return@runCatching false
            val file = dlg.file ?: return@runCatching false
            File(dir, file).writeText(content)
            true
        }.getOrDefault(false)
        onDone(ok)
    }

    override fun importJsonFile(onResult: (String?) -> Unit) {
        val text = runCatching {
            val dlg = FileDialog(null as Frame?, "Import Fraypad Layout", FileDialog.LOAD)
            dlg.isVisible = true
            val dir = dlg.directory ?: return@runCatching null
            val file = dlg.file ?: return@runCatching null
            File(dir, file).readText()
        }.getOrNull()
        onResult(text)
    }
}

actual fun createPlatformServices(): PlatformServices = DesktopPlatformServices()

actual fun Modifier.padSystemGestureExclusion(): Modifier = this

actual fun sha256(data: ByteArray): ByteArray = jvmSha256(data)
actual fun randomBytes(len: Int): ByteArray = jvmRandomBytes(len)
actual fun x25519(scalar: ByteArray, uCoord: ByteArray): ByteArray = jvmX25519(scalar, uCoord)
actual fun aeadSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> =
    jvmAeadSeal(key, nonce, aad, plaintext)
actual fun aeadOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray, tag: ByteArray): ByteArray? =
    jvmAeadOpen(key, nonce, aad, ct, tag)
actual fun base64UrlEncode(bytes: ByteArray): String = jvmBase64UrlEncode(bytes)
actual fun base64UrlDecode(str: String): ByteArray? = jvmBase64UrlDecode(str)
