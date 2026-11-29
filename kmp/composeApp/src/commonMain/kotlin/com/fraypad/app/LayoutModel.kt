package com.fraypad.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import kotlin.math.max
import kotlin.math.min

class LayoutUnitState(
    val key: String,
    val label: String,
    val designSize: Float,
    centreX: Float,
    centreY: Float,
    scale: Float = 1.0f,
) {
    var centreX by mutableFloatStateOf(centreX)
    var centreY by mutableFloatStateOf(centreY)
    var scale by mutableFloatStateOf(scale)

    fun pixelSize(canvasHeight: Float): Float = designSize * canvasHeight * scale
}

object LayoutDefaults {
    data class Def(val key: String, val label: String, val size: Float, val x: Float, val y: Float)

    val units = listOf(
        Def("left_stick", "L Stick", 0.440f, 0.180f, 0.475f),
        Def("right_stick", "R Stick", 0.245f, 0.915f, 0.825f),
        Def("dpad", "D-pad", 0.088f, 0.085f, 0.835f),
        Def("face", "Face", 0.155f, 0.795f, 0.520f),
        Def("left_shoulders", "LT / LB", 0.155f, 0.134f, 0.1025f),
        Def("right_shoulders", "RB / RT", 0.155f, 0.866f, 0.1025f),
        Def("menu", "Menu", 0.155f, 0.500f, 0.1025f),
    )

    fun createDefaultUnits(): List<LayoutUnitState> =
        units.map { LayoutUnitState(it.key, it.label, it.size, it.x, it.y, 1.0f) }
}

class LayoutStore(private val platform: PlatformServices) {
    companion object {
        private const val KEY_ACTIVE = "layout_active"
        private const val KEY_SLOTS = "layout_slots"
    }

    val slots = mutableStateMapOf<String, String>()

    init {
        val rawSlots = platform.loadSetting(KEY_SLOTS)
        if (!rawSlots.isNullOrBlank()) {
            parseSlotsBlob(rawSlots)
        }
    }

    fun loadActive(units: List<LayoutUnitState>) {
        val json = platform.loadSetting(KEY_ACTIVE) ?: return
        applyJson(units, json)
    }

    fun saveActive(units: List<LayoutUnitState>) {
        platform.saveSetting(KEY_ACTIVE, encodeUnits(units))
    }

    fun resetActive(units: List<LayoutUnitState>) {
        for (def in LayoutDefaults.units) {
            units.firstOrNull { it.key == def.key }?.let {
                it.centreX = def.x
                it.centreY = def.y
                it.scale = 1.0f
            }
        }
        saveActive(units)
    }

    fun saveSlot(name: String, units: List<LayoutUnitState>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        slots[clean] = encodeUnits(units)
        persistSlots()
    }

    fun loadSlot(name: String, units: List<LayoutUnitState>) {
        val json = slots[name] ?: return
        applyJson(units, json)
        saveActive(units)
    }

    fun deleteSlot(name: String) {
        slots.remove(name)
        persistSlots()
    }

    fun exportUnits(units: List<LayoutUnitState>): String = encodeUnits(units)

    fun importSlot(name: String, json: String, units: List<LayoutUnitState>): Boolean {
        val clean = name.trim().ifEmpty { "Imported" }
        val before = encodeUnits(units)
        applyJson(units, json)
        val after = encodeUnits(units)
        if (after == before && !json.contains("centre")) return false
        slots[clean] = after
        persistSlots()
        saveActive(units)
        return true
    }

    private fun persistSlots() {
        val encoded = slots.entries.joinToString("\n") { (k, v) ->
            "${k.replace("\n", " ")}\t${v.replace("\n", " ")}"
        }
        platform.saveSetting(KEY_SLOTS, encoded)
    }

    private fun parseSlotsBlob(blob: String) {
        for (line in blob.lineSequence()) {
            val tab = line.indexOf('\t')
            if (tab > 0 && tab < line.length - 1) {
                slots[line.substring(0, tab)] = line.substring(tab + 1)
            }
        }
    }

    private fun encodeUnits(units: List<LayoutUnitState>): String = buildString {
        append('{')
        units.forEachIndexed { idx, u ->
            if (idx > 0) append(',')
            append('"').append(u.key).append("\":{\"centre\":[")
            append(u.centreX).append(',').append(u.centreY)
            append("],\"scale\":").append(u.scale).append('}')
        }
        append('}')
    }

    private fun applyJson(units: List<LayoutUnitState>, json: String) {
        val entryRegex = Regex(""""([a-z_]+)"\s*:\s*\{\s*"centre"\s*:\s*\[\s*([0-9eE.+\-]+)\s*,\s*([0-9eE.+\-]+)\s*\]\s*,\s*"scale"\s*:\s*([0-9eE.+\-]+)\s*\}""")
        for (m in entryRegex.findAll(json)) {
            val key = m.groupValues[1]
            val cx = m.groupValues[2].toFloatOrNull() ?: continue
            val cy = m.groupValues[3].toFloatOrNull() ?: continue
            val sc = m.groupValues[4].toFloatOrNull() ?: continue
            units.firstOrNull { it.key == key }?.let {
                it.centreX = min(0.95f, max(0.05f, cx))
                it.centreY = min(0.95f, max(0.05f, cy))
                it.scale = min(1.6f, max(0.6f, sc))
            }
        }
    }
}
