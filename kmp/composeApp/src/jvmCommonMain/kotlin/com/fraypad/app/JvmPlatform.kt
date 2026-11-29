package com.fraypad.app

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

internal class JvmUdpSocket : UdpSocketHandle {
    private val socket = DatagramSocket()
    private var cachedHost: String? = null
    private var cachedAddr: InetAddress? = null

    override fun send(host: String, port: Int, data: ByteArray) {
        val cached = cachedAddr
        val addr = if (host == cachedHost && cached != null) {
            cached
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
        } catch (_: SocketException) {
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

internal fun jvmBroadcastAddresses(): List<String> {
    val addrs = LinkedHashSet<String>()
    addrs.add("255.255.255.255")
    runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
        for (iface in ifaces) {
            if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
            for (ia in iface.interfaceAddresses) {
                val bcast = ia.broadcast?.hostAddress ?: continue
                addrs.add(bcast)
            }
        }
    }
    return addrs.toList()
}

internal fun createJvmSignal(): ThreadSignal = object : ThreadSignal {
    private val lock = Object()
    override fun signal() {
        synchronized(lock) { lock.notifyAll() }
    }

    override fun awaitMs(timeoutMs: Long) {
        synchronized(lock) { lock.wait(timeoutMs) }
    }
}

internal fun jvmCurrentTimeMs(): Long = System.nanoTime() / 1_000_000L

internal fun jvmSpawnDaemon(name: String, block: () -> Unit) {
    thread(isDaemon = true, name = name, block = block)
}

internal fun jvmSleepMs(ms: Long) {
    Thread.sleep(ms)
}
