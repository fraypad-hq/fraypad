package com.fraypad.app

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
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
        val buf = ByteArray(256)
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

private val SECURE_RANDOM = SecureRandom()

internal fun jvmSha256(data: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(data)

internal fun jvmRandomBytes(len: Int): ByteArray =
    ByteArray(len).also { SECURE_RANDOM.nextBytes(it) }

internal fun jvmAeadSeal(
    key: ByteArray,
    nonce: ByteArray,
    aad: ByteArray,
    plaintext: ByteArray,
): Pair<ByteArray, ByteArray> {
    val cipher = ChaCha20Poly1305()
    cipher.init(true, AEADParameters(KeyParameter(key), 128, nonce, aad))
    val out = ByteArray(cipher.getOutputSize(plaintext.size))
    val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
    val total = len + cipher.doFinal(out, len)
    val ctLen = total - 16
    return out.copyOfRange(0, ctLen) to out.copyOfRange(ctLen, total)
}

internal fun jvmAeadOpen(
    key: ByteArray,
    nonce: ByteArray,
    aad: ByteArray,
    ct: ByteArray,
    tag: ByteArray,
): ByteArray? {
    val combined = ByteArray(ct.size + tag.size)
    ct.copyInto(combined, 0)
    tag.copyInto(combined, ct.size)
    val cipher = ChaCha20Poly1305()
    cipher.init(false, AEADParameters(KeyParameter(key), 128, nonce, aad))
    val out = ByteArray(cipher.getOutputSize(combined.size))
    return try {
        val len = cipher.processBytes(combined, 0, combined.size, out, 0)
        val total = len + cipher.doFinal(out, len)
        out.copyOfRange(0, total)
    } catch (_: InvalidCipherTextException) {
        null
    }
}

internal fun jvmX25519(scalar: ByteArray, uCoord: ByteArray): ByteArray {
    val out = ByteArray(32)
    X25519.scalarMult(scalar, 0, uCoord, 0, out, 0)
    return out
}

internal fun jvmBase64UrlEncode(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun jvmBase64UrlDecode(str: String): ByteArray? =
    runCatching { Base64.getUrlDecoder().decode(str.trim()) }.getOrNull()
