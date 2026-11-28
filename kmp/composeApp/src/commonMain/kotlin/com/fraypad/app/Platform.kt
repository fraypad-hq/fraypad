package com.fraypad.app

interface UdpSocketHandle {
    fun send(host: String, port: Int, data: ByteArray)
    fun receive(timeoutMs: Int): ByteArray?
    fun close()
}

interface ThreadSignal {
    fun signal()
    fun awaitMs(timeoutMs: Long)
}

interface PlatformServices {
    fun openUdpSocket(): UdpSocketHandle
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
}

expect fun createPlatformServices(): PlatformServices
