package com.fraypad.app

object Protocol {
    const val MAGIC: Short = 0xF3A9.toShort()
    const val VERSION: Byte = 1
    const val PACKET_SIZE: Int = 16
    const val DEFAULT_PORT: Int = 54321
    const val DISCOVERY_PORT_COUNT: Int = 5
    const val CAP_FLAGS_PRESENT: Int = Int.MIN_VALUE
    const val CAP_KBM: Int = 1 shl 0

    fun welcomeSupportsKbm(value: Int): Boolean =
        if (value and CAP_FLAGS_PRESENT == 0) true else (value and CAP_KBM) != 0

    enum class Kind(val id: Byte) {
        Hello(0),
        Welcome(1),
        Reject(2),
        Bye(3),
        Input(4),
        Heartbeat(5),
        Pong(6),
        Rumble(7),
        Resync(8),
        Discover(9),
        Announce(10);

        companion object {
            fun fromByte(b: Byte): Kind? = entries.firstOrNull { it.id == b }
        }
    }

    object RejectReason {
        const val SERVER_FULL = 0
        const val VERSION_MISMATCH = 1
    }

    object Codes {
        const val ROUTE_KBM: Int = 1 shl 15

        const val EV_SYN: Int = 0
        const val EV_KEY: Int = 1
        const val EV_REL: Int = 2
        const val EV_ABS: Int = 3

        const val BTN_SOUTH: Int = 0x130
        const val BTN_EAST: Int = 0x131
        const val BTN_NORTH: Int = 0x133
        const val BTN_WEST: Int = 0x134
        const val BTN_TL: Int = 0x136
        const val BTN_TR: Int = 0x137
        const val BTN_TL2: Int = 0x138
        const val BTN_TR2: Int = 0x139
        const val BTN_SELECT: Int = 0x13A
        const val BTN_START: Int = 0x13B
        const val BTN_MODE: Int = 0x13C
        const val BTN_THUMBL: Int = 0x13D
        const val BTN_THUMBR: Int = 0x13E

        const val ABS_X: Int = 0
        const val ABS_Y: Int = 1
        const val ABS_Z: Int = 2
        const val ABS_RX: Int = 3
        const val ABS_RY: Int = 4
        const val ABS_RZ: Int = 5
        const val ABS_HAT0X: Int = 16
        const val ABS_HAT0Y: Int = 17

        const val REL_X: Int = 0
        const val REL_Y: Int = 1
        const val REL_HWHEEL: Int = 6
        const val REL_WHEEL: Int = 8

        const val BTN_LEFT: Int = 0x110
        const val BTN_RIGHT: Int = 0x111
        const val BTN_MIDDLE: Int = 0x112
    }

    data class Packet(
        val kind: Kind,
        val playerId: Int = 0,
        val seqId: Int = 0,
        val eventType: Int = 0,
        val code: Int = 0,
        val value: Int = 0,
    ) {
        fun toBytes(): ByteArray {
            val out = ByteArray(PACKET_SIZE)
            putU16(out, 0, MAGIC.toInt() and 0xFFFF)
            out[2] = VERSION
            out[3] = kind.id
            putU16(out, 4, playerId)
            putU16(out, 6, seqId)
            putU16(out, 8, eventType)
            putU16(out, 10, code)
            putI32(out, 12, value)
            return out
        }

        val rumbleStrong: Int get() = code
        val rumbleWeak: Int get() = eventType
        val rumbleDurationMs: Int get() = value.coerceAtLeast(0)

        companion object {
            fun fromBytes(bytes: ByteArray, length: Int = bytes.size): Packet? {
                if (length < PACKET_SIZE) return null
                val magic = getU16(bytes, 0)
                if (magic != (MAGIC.toInt() and 0xFFFF)) return null
                if (bytes[2] != VERSION) return null
                val kind = Kind.fromByte(bytes[3]) ?: return null
                return Packet(
                    kind = kind,
                    playerId = getU16(bytes, 4),
                    seqId = getU16(bytes, 6),
                    eventType = getU16(bytes, 8),
                    code = getU16(bytes, 10),
                    value = getI32(bytes, 12),
                )
            }

            fun input(playerId: Int, seqId: Int, eventType: Int, code: Int, value: Int): Packet =
                Packet(Kind.Input, playerId, seqId, eventType, code, value)
        }
    }

    data class AnnounceInfo(val activeSlots: Int, val port: Int, val name: String)

    fun parseAnnounce(bytes: ByteArray, length: Int = bytes.size): AnnounceInfo? {
        if (length < PACKET_SIZE) return null
        val pkt = Packet.fromBytes(bytes, length) ?: return null
        if (pkt.kind != Kind.Announce) return null
        val port = pkt.value
        if (port !in 1..65535) return null
        val nameLen = (length - PACKET_SIZE).coerceIn(0, 48)
        val name = if (nameLen > 0) bytes.decodeToString(PACKET_SIZE, PACKET_SIZE + nameLen) else ""
        return AnnounceInfo(activeSlots = pkt.playerId, port = port, name = name)
    }

    private fun putU16(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putI32(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun getU16(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun getI32(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
}
