package com.fraypad.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.math.roundToInt

enum class ConnState {
    Disconnected,
    Connecting,
    Connected,
}

data class DiscoveredServer(
    val host: String,
    val port: Int,
    val name: String,
    val activeSlots: Int,
) {
    val address: String get() = "$host:$port"
}

class FraypadClient(private val platform: PlatformServices) {
    var connState by mutableStateOf(ConnState.Disconnected)
        private set
    var playerSlot by mutableIntStateOf(-1)
        private set
    var kbmSupported by mutableStateOf(true)
        private set
    var pingMs by mutableIntStateOf(-1)
        private set
    var statusText by mutableStateOf("Disconnected.")
        private set
    var statusIsError by mutableStateOf(false)
        private set
    var openSettingsRequested by mutableStateOf(false)
        private set
    var discoveryScanning by mutableStateOf(false)
        private set
    var hasScannedLan by mutableStateOf(false)
        private set
    var discoveryError by mutableStateOf<String?>(null)
        private set
    var discoveredServers by mutableStateOf<List<DiscoveredServer>>(emptyList())
        private set

    private var host: String = "127.0.0.1"
    private var port: Int = Protocol.DEFAULT_PORT

    @Volatile
    private var socket: UdpSocketHandle? = null

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var connectEpoch: Long = 0L

    private var seqGamepad: Int = 0
    private var seqKbm: Int = 0
    private val stateCache = HashMap<Long, Int>()
    private val stateLock = Any()

    @Volatile
    private var touchLeftX: Float = 0f

    @Volatile
    private var gyroLeftX: Float = 0f

    private val txQueue = ArrayDeque<ByteArray>()
    private val txLock = Any()
    private val txSignal = platform.createSignal()

    private val startTimeMs: Long = platform.currentTimeMs()
    private var lastPingEmitMs: Long = 0L

    fun consumeOpenSettings() {
        openSettingsRequested = false
    }

    fun scanLan(
        basePort: Int = Protocol.DEFAULT_PORT,
        portCount: Int = Protocol.DISCOVERY_PORT_COUNT,
        timeoutMs: Int = 900,
    ) {
        if (discoveryScanning) return
        Snapshot.withMutableSnapshot {
            discoveryScanning = true
            discoveryError = null
        }
        platform.spawnDaemon("fraypad-discover") {
            val found = LinkedHashMap<String, DiscoveredServer>()
            var scanErr: String? = null
            val sock = try {
                platform.openUdpSocket()
            } catch (e: Exception) {
                scanErr = e.message ?: "Failed to open UDP socket"
                null
            }
            if (sock != null) {
                try {
                    sock.setBroadcast(true)
                    val probe = Protocol.Packet(Protocol.Kind.Discover).toBytes()
                    val targets = platform.broadcastAddresses().ifEmpty { listOf("255.255.255.255") }
                    fun sendPort(port: Int) {
                        for (target in targets) {
                            runCatching { sock.send(target, port, probe) }
                        }
                        if (host != "127.0.0.1" && host.isNotBlank()) {
                            runCatching { sock.send(host, port, probe) }
                        }
                    }

                    val startMs = platform.currentTimeMs()
                    var deadline = startMs + timeoutMs
                    var probedFallback = false
                    sendPort(basePort)

                    while (true) {
                        val now = platform.currentTimeMs()
                        val remaining = (deadline - now).toInt()
                        if (remaining <= 0) break
                        if (!probedFallback && found.isEmpty() && now - startMs >= 200L) {
                            probedFallback = true
                            for (offset in 1 until portCount) {
                                sendPort(basePort + offset)
                            }
                        }
                        val dgram = sock.receiveFrom(remaining.coerceAtMost(120)) ?: continue
                        val info = Protocol.parseAnnounce(dgram.data) ?: continue
                        val srv = DiscoveredServer(
                            host = dgram.senderHost,
                            port = info.port,
                            name = info.name,
                            activeSlots = info.activeSlots,
                        )
                        if (found.put(srv.address, srv) == null) {
                            val partial = found.values.toList()
                            Snapshot.withMutableSnapshot {
                                discoveredServers = partial
                            }
                            // Once a server replies, wrap up quickly instead of spinning.
                            val settleDeadline = platform.currentTimeMs() + 150L
                            if (settleDeadline < deadline) {
                                deadline = settleDeadline
                            }
                        }
                    }
                } catch (e: Exception) {
                    scanErr = e.message ?: "LAN scan failed"
                } finally {
                    runCatching { sock.close() }
                }
            }
            val list = found.values.toList()
            Snapshot.withMutableSnapshot {
                discoveredServers = list
                discoveryError = scanErr
                hasScannedLan = true
                discoveryScanning = false
            }
        }
    }

    fun setServer(addr: String) {
        val trimmed = addr.trim()
        val colon = trimmed.lastIndexOf(':')
        if (colon > 0 && colon < trimmed.length - 1) {
            host = trimmed.substring(0, colon)
            port = trimmed.substring(colon + 1).toIntOrNull() ?: Protocol.DEFAULT_PORT
        } else if (trimmed.isNotEmpty()) {
            host = trimmed
            port = Protocol.DEFAULT_PORT
        }
    }

    fun connect() {
        val epoch = ++connectEpoch
        val prevHost = host
        val prevPort = port
        val (prevSock, hadSlot) = teardownSession(
            nextState = ConnState.Connecting,
            statusOverride = "Connecting to $host:$port...",
        )

        platform.spawnDaemon("fraypad-connect") {
            if (prevSock != null) {
                if (hadSlot) {
                    runCatching { prevSock.send(prevHost, prevPort, Protocol.Packet(Protocol.Kind.Bye).toBytes()) }
                }
                runCatching { prevSock.close() }
            }
            if (connectEpoch != epoch) return@spawnDaemon

            val sock = try {
                platform.openUdpSocket()
            } catch (e: Exception) {
                if (connectEpoch == epoch) {
                    Snapshot.withMutableSnapshot {
                        connState = ConnState.Disconnected
                        statusText = "Socket error: ${e.message}"
                        statusIsError = true
                        openSettingsRequested = true
                    }
                }
                return@spawnDaemon
            }

            if (connectEpoch != epoch) {
                runCatching { sock.close() }
                return@spawnDaemon
            }

            socket = sock
            running = true
            platform.setLowLatencyWifi(true)

            platform.spawnDaemon("fraypad-rx") {
                rxLoop(sock)
            }
            platform.spawnDaemon("fraypad-tx") {
                txLoop(sock)
            }
            platform.spawnDaemon("fraypad-hb") {
                heartbeatLoop(sock)
            }
        }
    }

    fun disconnect(
        sendBye: Boolean = true,
        statusOverride: String? = null,
        isError: Boolean = false,
        promptSettings: Boolean = false,
    ) {
        ++connectEpoch
        val targetHost = host
        val targetPort = port
        val (sock, hadSlot) = teardownSession(
            nextState = ConnState.Disconnected,
            statusOverride = statusOverride ?: "Disconnected.",
            isError = isError,
            promptSettings = promptSettings,
        )
        if (sock != null) {
            if (sendBye && hadSlot) {
                platform.spawnDaemon("fraypad-bye") {
                    runCatching { sock.send(targetHost, targetPort, Protocol.Packet(Protocol.Kind.Bye).toBytes()) }
                    runCatching { sock.close() }
                }
            } else {
                runCatching { sock.close() }
            }
        }
    }

    private fun teardownSession(
        nextState: ConnState,
        statusOverride: String,
        isError: Boolean = false,
        promptSettings: Boolean = false,
    ): Pair<UdpSocketHandle?, Boolean> {
        running = false
        txSignal.signal()
        val sock = socket
        socket = null
        val hadSlot = playerSlot >= 0
        platform.setLowLatencyWifi(false)
        platform.rumble(0, 0, 0)
        synchronized(stateLock) {
            stateCache.clear()
            seqGamepad = 0
            seqKbm = 0
        }
        touchLeftX = 0f
        gyroLeftX = 0f
        synchronized(txLock) {
            txQueue.clear()
        }
        Snapshot.withMutableSnapshot {
            connState = nextState
            playerSlot = -1
            kbmSupported = true
            pingMs = -1
            statusText = statusOverride
            statusIsError = isError
            if (promptSettings) {
                openSettingsRequested = true
            }
        }
        return sock to hadSlot
    }

    private fun enqueueSend(bytes: ByteArray) {
        if (!running || socket == null) return
        synchronized(txLock) {
            if (txQueue.size > 256) {
                txQueue.removeFirst()
            }
            txQueue.addLast(bytes)
        }
        txSignal.signal()
    }

    private fun txLoop(sock: UdpSocketHandle) {
        while (running && socket === sock) {
            val next = synchronized(txLock) {
                if (txQueue.isEmpty()) null else txQueue.removeFirst()
            }
            if (next != null) {
                runCatching { sock.send(host, port, next) }
            } else {
                txSignal.awaitMs(100)
            }
        }
    }

    fun sendButton(code: Int, pressed: Boolean) {
        sendInput(Protocol.Codes.EV_KEY, code, if (pressed) 1 else 0)
    }

    fun sendKey(keyCode: Int, pressed: Boolean) {
        sendInput(Protocol.Codes.EV_KEY or Protocol.Codes.ROUTE_KBM, keyCode, if (pressed) 1 else 0)
    }

    fun sendMouseButton(btnCode: Int, pressed: Boolean) {
        sendInput(Protocol.Codes.EV_KEY or Protocol.Codes.ROUTE_KBM, btnCode, if (pressed) 1 else 0)
    }

    private fun emitCombinedLeftX() {
        val combined = (touchLeftX + gyroLeftX).coerceIn(-1f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_X, scaleAxis(combined))
    }

    fun sendStickLeft(x: Float, y: Float) {
        touchLeftX = x
        emitCombinedLeftX()
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_Y, scaleAxis(y))
    }

    fun sendGyroLeftX(x: Float) {
        gyroLeftX = x
        emitCombinedLeftX()
    }

    fun sendStickRight(x: Float, y: Float) {
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_RX, scaleAxis(x))
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_RY, scaleAxis(y))
    }

    fun sendTriggerLeft(value: Float) {
        val v = value.coerceIn(0f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_Z, scaleTrigger(v))
    }

    fun sendTriggerRight(value: Float) {
        val v = value.coerceIn(0f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_RZ, scaleTrigger(v))
    }

    fun sendThumbLeft(pressed: Boolean) = sendButton(Protocol.Codes.BTN_THUMBL, pressed)
    fun sendThumbRight(pressed: Boolean) = sendButton(Protocol.Codes.BTN_THUMBR, pressed)

    fun sendDpadX(value: Int) {
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_HAT0X, value.coerceIn(-1, 1))
    }

    fun sendDpadY(value: Int) {
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_HAT0Y, value.coerceIn(-1, 1))
    }

    fun sendMouseMove(dx: Int, dy: Int) {
        sendInput(Protocol.Codes.EV_REL or Protocol.Codes.ROUTE_KBM, Protocol.Codes.REL_X, dx)
        sendInput(Protocol.Codes.EV_REL or Protocol.Codes.ROUTE_KBM, Protocol.Codes.REL_Y, dy)
    }

    fun sendScroll(vertical: Int, horizontal: Int) {
        if (vertical != 0) {
            sendInput(Protocol.Codes.EV_REL or Protocol.Codes.ROUTE_KBM, Protocol.Codes.REL_WHEEL, vertical)
        }
        if (horizontal != 0) {
            sendInput(Protocol.Codes.EV_REL or Protocol.Codes.ROUTE_KBM, Protocol.Codes.REL_HWHEEL, horizontal)
        }
    }

    fun neutralizeAll() {
        val slot = playerSlot
        if (socket == null || connState != ConnState.Connected || slot < 0) return
        val packets = synchronized(stateLock) {
            val out = ArrayList<Protocol.Packet>()
            for ((key, value) in stateCache) {
                if (value == 0) continue
                val eventType = ((key ushr 16) and 0xFFFFL).toInt()
                val code = (key and 0xFFFFL).toInt()
                val isKbm = (eventType and Protocol.Codes.ROUTE_KBM) != 0
                val seq = if (isKbm) {
                    seqKbm = (seqKbm + 1) and 0xFFFF
                    seqKbm
                } else {
                    seqGamepad = (seqGamepad + 1) and 0xFFFF
                    seqGamepad
                }
                out.add(Protocol.Packet.input(slot, seq, eventType, code, 0))
            }
            stateCache.clear()
            out
        }
        for (pkt in packets) {
            enqueueSend(pkt.toBytes())
        }
    }

    private fun sendInput(eventType: Int, code: Int, value: Int) {
        if (socket == null || connState != ConnState.Connected) return
        val slot = playerSlot
        if (slot < 0) return

        val packet = synchronized(stateLock) {
            val isKbm = (eventType and Protocol.Codes.ROUTE_KBM) != 0
            val seq = if (isKbm) {
                seqKbm = (seqKbm + 1) and 0xFFFF
                seqKbm
            } else {
                seqGamepad = (seqGamepad + 1) and 0xFFFF
                seqGamepad
            }
            if ((eventType and 0x7FFF) != Protocol.Codes.EV_REL) {
                stateCache[(eventType.toLong() shl 16) or (code.toLong() and 0xFFFFL)] = value
            }
            Protocol.Packet.input(slot, seq, eventType, code, value)
        }
        enqueueSend(packet.toBytes())
    }

    private fun resyncState() {
        val slot = playerSlot
        if (slot < 0) return
        val packets = synchronized(stateLock) {
            stateCache.entries.map { (key, value) ->
                val eventType = ((key ushr 16) and 0xFFFFL).toInt()
                val code = (key and 0xFFFFL).toInt()
                val isKbm = (eventType and Protocol.Codes.ROUTE_KBM) != 0
                val seq = if (isKbm) {
                    seqKbm = (seqKbm + 1) and 0xFFFF
                    seqKbm
                } else {
                    seqGamepad = (seqGamepad + 1) and 0xFFFF
                    seqGamepad
                }
                Protocol.Packet.input(slot, seq, eventType, code, value)
            }
        }
        for (pkt in packets) {
            enqueueSend(pkt.toBytes())
        }
    }

    private fun rxLoop(sock: UdpSocketHandle) {
        var lastContactMs = platform.currentTimeMs()
        while (running && socket === sock) {
            val bytes = sock.receive(50)
            if (!running || socket !== sock) break
            val nowMs = platform.currentTimeMs()
            if (bytes == null) {
                if (connState == ConnState.Connected && nowMs - lastContactMs >= 3000L) {
                    disconnect(
                        sendBye = false,
                        statusOverride = "Lost contact with server.",
                        isError = true,
                        promptSettings = true,
                    )
                    break
                }
                continue
            }

            val pkt = Protocol.Packet.fromBytes(bytes) ?: continue
            lastContactMs = nowMs

            when (pkt.kind) {
                Protocol.Kind.Welcome -> {
                    synchronized(stateLock) {
                        seqGamepad = 0
                        seqKbm = 0
                        stateCache.clear()
                    }
                    Snapshot.withMutableSnapshot {
                        playerSlot = pkt.playerId
                        kbmSupported = Protocol.welcomeSupportsKbm(pkt.value)
                        connState = ConnState.Connected
                        statusText = "Connected as Player ${pkt.playerId + 1}"
                        statusIsError = false
                    }
                }
                Protocol.Kind.Reject -> {
                    val why = if (pkt.value == Protocol.RejectReason.SERVER_FULL) {
                        "server is full"
                    } else {
                        "version mismatch"
                    }
                    disconnect(
                        sendBye = false,
                        statusOverride = "Rejected: $why.",
                        isError = true,
                        promptSettings = true,
                    )
                    break
                }
                Protocol.Kind.Rumble -> {
                    platform.rumble(pkt.rumbleStrong, pkt.rumbleWeak, pkt.rumbleDurationMs)
                }
                Protocol.Kind.Resync -> {
                    resyncState()
                }
                Protocol.Kind.Pong -> {
                    val elapsed = (nowMs - startTimeMs).toInt()
                    val rtt = (elapsed - pkt.value).coerceAtLeast(0)
                    Snapshot.withMutableSnapshot {
                        pingMs = rtt
                        if (nowMs - lastPingEmitMs >= 400L) {
                            lastPingEmitMs = nowMs
                            val slot = playerSlot
                            if (connState == ConnState.Connected && slot >= 0) {
                                statusText = "P${slot + 1}  |  $rtt ms"
                                statusIsError = false
                            }
                        }
                    }
                }
                else -> {}
            }
        }
    }

    private fun heartbeatLoop(sock: UdpSocketHandle) {
        var helloAttempts = 0
        while (running && socket === sock) {
            when (connState) {
                ConnState.Connecting -> {
                    if (helloAttempts >= 5) {
                        disconnect(
                            sendBye = false,
                            statusOverride = "No response from $host:$port.",
                            isError = true,
                            promptSettings = true,
                        )
                        break
                    }
                    helloAttempts++
                    enqueueSend(Protocol.Packet(Protocol.Kind.Hello).toBytes())
                    platform.sleepMs(500)
                }
                ConnState.Connected -> {
                    val elapsed = (platform.currentTimeMs() - startTimeMs).toInt()
                    val hb = Protocol.Packet(Protocol.Kind.Heartbeat, value = elapsed)
                    enqueueSend(hb.toBytes())
                    platform.sleepMs(500)
                }
                ConnState.Disconnected -> break
            }
        }
    }

    private fun scaleAxis(v: Float): Int =
        (v.coerceIn(-1f, 1f) * 32767f).roundToInt()

    private fun scaleTrigger(v: Float): Int =
        (v.coerceIn(0f, 1f) * 255f).roundToInt()
}
