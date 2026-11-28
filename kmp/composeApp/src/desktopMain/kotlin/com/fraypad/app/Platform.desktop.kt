package com.fraypad.app

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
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

    override fun receive(timeoutMs: Int): ByteArray? {
        socket.soTimeout = timeoutMs
        val buf = ByteArray(64)
        val pkt = DatagramPacket(buf, buf.size)
        return try {
            socket.receive(pkt)
            buf.copyOf(pkt.length)
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: Exception) {
            null
        }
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
}

actual fun createPlatformServices(): PlatformServices = DesktopPlatformServices()
