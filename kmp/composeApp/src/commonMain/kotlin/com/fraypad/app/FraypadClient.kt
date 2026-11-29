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
    val serverId: ByteArray,
    val name: String,
    val activeSlots: Int,
    val isPinned: Boolean = false,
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

    private var serverKey: ByteArray? = platform.loadSetting("server_key")
        ?.let { Crypto.decodeBase64Url(it) }
        ?.takeIf { it.size == 32 }

    var isPaired by mutableStateOf(serverKey != null)
        private set
    var pairingBusy by mutableStateOf(false)
        private set
    var pairingError by mutableStateOf<String?>(null)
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
    private var c2sSeq: Long = 1L
    private val s2cReplay = Crypto.ReplayWindow()
    private val stateCache = HashMap<Long, Int>()
    private val stateLock = Any()

    @Volatile
    private var touchLeftX: Float = 0f

    @Volatile
    private var gyroLeftX: Float = 0f

    @Volatile
    private var touchLeftY: Float = 0f

    @Volatile
    private var gyroLeftY: Float = 0f

    @Volatile
    private var touchRightX: Float = 0f

    @Volatile
    private var gyroRightX: Float = 0f

    @Volatile
    private var touchRightY: Float = 0f

    @Volatile
    private var gyroRightY: Float = 0f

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
                        val pinnedId = serverKey?.let { Crypto.serverFingerprint(it) }
                        val matchesPin = pinnedId != null && info.serverId.contentEquals(pinnedId)
                        val srv = DiscoveredServer(
                            host = dgram.senderHost,
                            port = info.port,
                            serverId = info.serverId,
                            name = info.name,
                            activeSlots = info.activeSlots,
                            isPinned = matchesPin,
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

    fun pinnedServerId(): ByteArray? = serverKey?.let { Crypto.serverFingerprint(it) }

    fun unpair() {
        disconnect(sendBye = true)
        serverKey = null
        platform.saveSetting("server_key", "")
        Snapshot.withMutableSnapshot {
            isPaired = false
            pairingError = null
        }
    }

    fun applyPairedKey(addr: String, key: ByteArray) {
        if (key.size != 32) return
        val copy = key.copyOf()
        serverKey = copy
        platform.saveSetting("server_key", Crypto.encodeBase64Url(copy))
        setServer(addr)
        Snapshot.withMutableSnapshot {
            isPaired = true
            pairingError = null
        }
    }

    fun pairWithPin(addr: String, pin: String, onSuccess: () -> Unit) {
        val cleanPin = pin.trim()
        if (cleanPin.length != 6 || cleanPin.any { !it.isDigit() }) {
            Snapshot.withMutableSnapshot {
                pairingError = "Enter the 6-digit PIN shown by the server."
            }
            return
        }
        if (pairingBusy) return
        setServer(addr)
        val targetHost = host
        val targetPort = port
        Snapshot.withMutableSnapshot {
            pairingBusy = true
            pairingError = null
        }

        platform.spawnDaemon("fraypad-pair") {
            var newKey: ByteArray? = null
            var err: String? = null
            val sock = try {
                platform.openUdpSocket()
            } catch (e: Exception) {
                err = e.message ?: "Failed to open UDP socket"
                null
            }
            if (sock != null) {
                try {
                    val clientPriv = randomBytes(32)
                    val clientPk = x25519(clientPriv, Crypto.X25519_BASEPOINT)
                    val req = Protocol.encodePairReq(clientPk)
                    sock.send(targetHost, targetPort, req)
                    val resp = sock.receive(1500)
                    if (resp == null) {
                        err = "No pairing reply from $targetHost:$targetPort"
                    } else {
                        newKey = Protocol.openPairResp(clientPriv, cleanPin, resp)
                        if (newKey == null) {
                            err = "Invalid PIN or rejected by server"
                        }
                    }
                } catch (e: Exception) {
                    err = e.message ?: "Pairing failed"
                } finally {
                    runCatching { sock.close() }
                }
            }

            if (newKey != null) {
                applyPairedKey("$targetHost:$targetPort", newKey)
                Snapshot.withMutableSnapshot {
                    pairingBusy = false
                    pairingError = null
                }
                onSuccess()
            } else {
                Snapshot.withMutableSnapshot {
                    pairingBusy = false
                    pairingError = err ?: "Pairing failed"
                }
            }
        }
    }

    private fun nextRandomStartSeq(): Long {
        val r = randomBytes(6)
        var v = 0L
        for (i in 0 until 6) {
            v = (v shl 8) or (r[i].toLong() and 0xFFL)
        }
        return (v and 0x0000_FFFF_FFFF_FFFFL) + 1L
    }

    fun connect() {
        val key = serverKey
        if (key == null) {
            Snapshot.withMutableSnapshot {
                connState = ConnState.Disconnected
                statusText = "Pair with server first (PIN or QR)."
                statusIsError = true
                openSettingsRequested = true
            }
            return
        }

        val epoch = ++connectEpoch
        val prevHost = host
        val prevPort = port
        val (prevSock, hadSlot) = teardownSession(
            nextState = ConnState.Connecting,
            statusOverride = "Connecting to $host:$port...",
        )

        synchronized(txLock) {
            c2sSeq = nextRandomStartSeq()
        }
        s2cReplay.reset()

        platform.spawnDaemon("fraypad-connect") {
            if (prevSock != null) {
                if (hadSlot) {
                    val byeBytes = synchronized(txLock) {
                        Protocol.sealPacket(key, Protocol.DIR_C2S, c2sSeq++, Protocol.Packet(Protocol.Kind.Bye))
                    }
                    runCatching { prevSock.send(prevHost, prevPort, byeBytes) }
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
            val key = serverKey
            if (sendBye && hadSlot && key != null) {
                val byeBytes = synchronized(txLock) {
                    Protocol.sealPacket(key, Protocol.DIR_C2S, c2sSeq++, Protocol.Packet(Protocol.Kind.Bye))
                }
                platform.spawnDaemon("fraypad-bye") {
                    runCatching { sock.send(targetHost, targetPort, byeBytes) }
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
        touchLeftY = 0f
        gyroLeftY = 0f
        touchRightX = 0f
        gyroRightX = 0f
        touchRightY = 0f
        gyroRightY = 0f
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

    private fun enqueueSend(pkt: Protocol.Packet) {
        if (!running || socket == null) return
        val key = serverKey ?: return
        synchronized(txLock) {
            if (txQueue.size > 256) {
                txQueue.removeFirst()
            }
            val sealed = Protocol.sealPacket(key, Protocol.DIR_C2S, c2sSeq++, pkt)
            txQueue.addLast(sealed)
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

    private fun emitCombinedLeftY() {
        val combined = (touchLeftY + gyroLeftY).coerceIn(-1f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_Y, scaleAxis(combined))
    }

    fun sendStickLeft(x: Float, y: Float) {
        touchLeftX = x
        touchLeftY = y
        emitCombinedLeftX()
        emitCombinedLeftY()
    }

    fun sendGyroLeftX(x: Float) {
        gyroLeftX = x
        emitCombinedLeftX()
    }

    fun sendGyroLeftY(y: Float) {
        gyroLeftY = y
        emitCombinedLeftY()
    }

    private fun emitCombinedRightX() {
        val combined = (touchRightX + gyroRightX).coerceIn(-1f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_RX, scaleAxis(combined))
    }

    private fun emitCombinedRightY() {
        val combined = (touchRightY + gyroRightY).coerceIn(-1f, 1f)
        sendInput(Protocol.Codes.EV_ABS, Protocol.Codes.ABS_RY, scaleAxis(combined))
    }

    fun sendStickRight(x: Float, y: Float) {
        touchRightX = x
        touchRightY = y
        emitCombinedRightX()
        emitCombinedRightY()
    }

    fun sendGyroRightX(x: Float) {
        gyroRightX = x
        emitCombinedRightX()
    }

    fun sendGyroRightY(y: Float) {
        gyroRightY = y
        emitCombinedRightY()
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
            enqueueSend(pkt)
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
        enqueueSend(packet)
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
            enqueueSend(pkt)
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

            val key = serverKey ?: continue
            val opened = Protocol.openPacket(key, Protocol.DIR_S2C, bytes) ?: continue
            if (!s2cReplay.checkAndAccept(opened.seq)) continue
            val pkt = opened.packet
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
                    enqueueSend(Protocol.Packet(Protocol.Kind.Hello))
                    platform.sleepMs(500)
                }
                ConnState.Connected -> {
                    val elapsed = (platform.currentTimeMs() - startTimeMs).toInt()
                    val hb = Protocol.Packet(Protocol.Kind.Heartbeat, value = elapsed)
                    enqueueSend(hb)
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
