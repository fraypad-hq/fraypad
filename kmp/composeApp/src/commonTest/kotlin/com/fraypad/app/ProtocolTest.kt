package com.fraypad.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProtocolTest {
    @Test
    fun packetRoundTrips16Bytes() {
        val pkt = Protocol.Packet.input(
            playerId = 2,
            seqId = 42,
            eventType = Protocol.Codes.EV_ABS,
            code = Protocol.Codes.ABS_Z,
            value = 255,
        )
        val bytes = pkt.toBytes()
        assertEquals(Protocol.PACKET_SIZE, bytes.size)

        val decoded = Protocol.Packet.fromBytes(bytes)
        assertNotNull(decoded)
        assertEquals(Protocol.Kind.Input, decoded.kind)
        assertEquals(2, decoded.playerId)
        assertEquals(42, decoded.seqId)
        assertEquals(Protocol.Codes.EV_ABS, decoded.eventType)
        assertEquals(Protocol.Codes.ABS_Z, decoded.code)
        assertEquals(255, decoded.value)
    }

    @Test
    fun rumbleParamsRoundTrip() {
        val pkt = Protocol.Packet(
            kind = Protocol.Kind.Rumble,
            playerId = 0,
            seqId = 0,
            eventType = 0x1234, // weak
            code = 0xABCD,      // strong
            value = 350,        // duration_ms
        )
        val decoded = Protocol.Packet.fromBytes(pkt.toBytes())
        assertNotNull(decoded)
        assertEquals(0xABCD, decoded.rumbleStrong)
        assertEquals(0x1234, decoded.rumbleWeak)
        assertEquals(350, decoded.rumbleDurationMs)
    }

    @Test
    fun rejectsBadMagicOrTruncated() {
        assertNull(Protocol.Packet.fromBytes(ByteArray(15)))
        val bad = Protocol.Packet(Protocol.Kind.Hello).toBytes()
        bad[0] = 0
        assertNull(Protocol.Packet.fromBytes(bad))
    }

    @Test
    fun parseAnnounceDecodesHeaderAndName() {
        val header = Protocol.Packet(
            kind = Protocol.Kind.Announce,
            playerId = 2,
            value = 54321,
        ).toBytes()
        val serverId = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val name = "fraypad-box".encodeToByteArray()
        val datagram = header + serverId + name
        val info = Protocol.parseAnnounce(datagram)
        assertNotNull(info)
        assertEquals(2, info.activeSlots)
        assertEquals(54321, info.port)
        assertEquals("fraypad-box", info.name)
    }
}
