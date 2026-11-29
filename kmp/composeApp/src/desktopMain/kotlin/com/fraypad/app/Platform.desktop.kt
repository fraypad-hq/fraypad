package com.fraypad.app

import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.prefs.Preferences
import kotlin.concurrent.thread

private class DesktopUdpSocket : UdpSocketHandle {
    private val socket = DatagramSocket()
    private var cachedHost: String? = null
    private var cachedAddr: InetAddress? = null

    override fun send(host: String, port: Int, data: ByteArray) {
        val addr = if (host == cachedHost && cachedAddr != null) {
            cachedAddr!!
        } else {
            InetAddress.getByName(host).also {
                cachedHost = host
                cachedAddr = it
            }
        }
        socket.send(DatagramPacket(data, data.size, addr, port))
    }

    override fun receive(timeoutMs: Int): ByteArray? = receiveFrom(timeoutMs)?.data

    override fun receiveFrom(timeoutMs: Int): ReceivedDatagram? {
        socket.soTimeout = timeoutMs
        val buf = ByteArray(64)
        val pkt = DatagramPacket(buf, buf.size)
        return try {
            socket.receive(pkt)
            val sender = pkt.address?.hostAddress ?: return null
            ReceivedDatagram(sender, buf.copyOf(pkt.length))
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun setBroadcast(enabled: Boolean) {
        socket.broadcast = enabled
    }

    override fun close() {
        socket.close()
    }
}

class DesktopPlatformServices : PlatformServices {
    private val prefs = Preferences.userNodeForPackage(DesktopPlatformServices::class.java)

    override fun openUdpSocket(): UdpSocketHandle = DesktopUdpSocket()

    override fun createSignal(): ThreadSignal = object : ThreadSignal {
        private val lock = Object()
        override fun signal() {
            synchronized(lock) { lock.notifyAll() }
        }
        override fun awaitMs(timeoutMs: Long) {
            synchronized(lock) { lock.wait(timeoutMs) }
        }
    }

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

    override fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L

    override fun spawnDaemon(name: String, block: () -> Unit) {
        thread(isDaemon = true, name = name, block = block)
    }

    override fun sleepMs(ms: Long) {
        Thread.sleep(ms)
    }

    override fun setGyroListener(listener: ((steerX: Float) -> Unit)?) = Unit
    override fun setGyroSensitivity(sensitivity: Float) = Unit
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
