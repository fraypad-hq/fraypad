package com.fraypad.app

import androidx.compose.ui.Modifier

data class ReceivedDatagram(val senderHost: String, val data: ByteArray)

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
    fun setGyroListener(listener: ((steerX: Float) -> Unit)?)
    fun setGyroSensitivity(sensitivity: Float)
    fun calibrateGyro()
    fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?)
    fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit)
    fun importJsonFile(onResult: (String?) -> Unit)
}

expect fun createPlatformServices(): PlatformServices

expect fun Modifier.padSystemGestureExclusion(): Modifier
