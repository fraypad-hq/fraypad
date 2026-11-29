package com.fraypad.app

import androidx.compose.ui.Modifier

data class ReceivedDatagram(val senderHost: String, val data: ByteArray)

enum class GyroTarget(val label: String) {
    NONE("None"),
    LEFT("L-Stick"),
    RIGHT("R-Stick"),
}

enum class GyroMode(val label: String) {
    X("X"),
    Y("Y"),
    BOTH("360°"),
}

enum class GyroStyle(val label: String) {
    ROLL("Roll"),
    YAW("Yaw"),
}

interface UdpSocketHandle {
    fun send(host: String, port: Int, data: ByteArray)
    fun receive(timeoutMs: Int): ByteArray?
    fun receiveFrom(timeoutMs: Int): ReceivedDatagram?
    fun setBroadcast(enabled: Boolean)
    fun close()
}

interface ThreadSignal {
    fun signal()
    fun awaitMs(timeoutMs: Long)
}

interface PlatformServices {
    fun openUdpSocket(): UdpSocketHandle
    fun broadcastAddresses(): List<String> = listOf("255.255.255.255")
    fun createSignal(): ThreadSignal
    fun rumble(strong: Int, weak: Int, durationMs: Int)
    fun hapticTap(durationMs: Int)
    fun setLowLatencyWifi(enabled: Boolean)
    fun loadSetting(key: String): String?
    fun saveSetting(key: String, value: String)
    fun copyToClipboard(text: String)
    fun readFromClipboard(): String?
    fun currentTimeMs(): Long
    fun spawnDaemon(name: String, block: () -> Unit)
    fun sleepMs(ms: Long)
    fun setGyroListener(listener: ((x: Float, y: Float) -> Unit)?)
    fun setGyroConfig(sensitivityX: Float, sensitivityY: Float, style: GyroStyle)
    fun calibrateGyro()
    fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?)
    fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit)
    fun importJsonFile(onResult: (String?) -> Unit)
    val supportsQrScan: Boolean get() = false
    fun scanPairingQr(onResult: (String?) -> Unit) = onResult(null)
    fun setLandscapeMode(landscape: Boolean) = Unit
}

expect fun createPlatformServices(): PlatformServices

expect fun Modifier.padSystemGestureExclusion(): Modifier

expect fun sha256(data: ByteArray): ByteArray

expect fun randomBytes(len: Int): ByteArray

expect fun x25519(scalar: ByteArray, uCoord: ByteArray): ByteArray

expect fun aeadSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray>

expect fun aeadOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray, tag: ByteArray): ByteArray?

expect fun base64UrlEncode(bytes: ByteArray): String

expect fun base64UrlDecode(str: String): ByteArray?
