package com.fraypad.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakePlatformServices : PlatformServices {
    private val settings = HashMap<String, String>()
    override fun openUdpSocket(): UdpSocketHandle = error("unused")
    override fun createSignal(): ThreadSignal = error("unused")
    override fun rumble(strong: Int, weak: Int, durationMs: Int) = Unit
    override fun hapticTap(durationMs: Int) = Unit
    override fun setLowLatencyWifi(enabled: Boolean) = Unit
    override fun loadSetting(key: String): String? = settings[key]
    override fun saveSetting(key: String, value: String) {
        settings[key] = value
    }
    override fun copyToClipboard(text: String) = Unit
    override fun readFromClipboard(): String? = null
    override fun currentTimeMs(): Long = 0L
    override fun spawnDaemon(name: String, block: () -> Unit) = Unit
    override fun sleepMs(ms: Long) = Unit
    override fun setGyroListener(listener: ((x: Float, y: Float) -> Unit)?) = Unit
    override fun setGyroConfig(sensitivityX: Float, sensitivityY: Float, style: GyroStyle) = Unit
    override fun calibrateGyro() = Unit
    override fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?) = Unit
    override fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit) = onDone(false)
    override fun importJsonFile(onResult: (String?) -> Unit) = onResult(null)
}

class LayoutStoreTest {
    @Test
    fun saveLoadResetAndClampWork() {
        val platform = FakePlatformServices()
        val store = LayoutStore(platform)
        val units = LayoutDefaults.createDefaultUnits()

        units.first { it.key == "left_stick" }.apply {
            centreX = 0.30f
            centreY = 0.60f
            scale = 1.25f
        }
        store.saveSlot("Custom", units)
        assertTrue(store.slots.containsKey("Custom"))

        store.resetActive(units)
        assertEquals(0.180f, units.first { it.key == "left_stick" }.centreX)

        store.loadSlot("Custom", units)
        assertEquals(0.30f, units.first { it.key == "left_stick" }.centreX)
        assertEquals(1.25f, units.first { it.key == "left_stick" }.scale)

        val imported = store.importSlot(
            "Clamped",
            """{"face":{"centre":[0.01,0.99],"scale":4.0}}""",
            units,
        )
        assertTrue(imported)
        val face = units.first { it.key == "face" }
        assertEquals(0.05f, face.centreX)
        assertEquals(0.95f, face.centreY)
        assertEquals(1.6f, face.scale)

        assertFalse(store.importSlot("Bad", "not json", units))
        store.deleteSlot("Custom")
        assertFalse(store.slots.containsKey("Custom"))
    }
}
