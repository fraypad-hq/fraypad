package com.fraypad.app

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CryptoTest {
    @Test
    fun aeadWrapperRoundTripsAndRejectsTamper() {
        val key = ByteArray(32) { 0x42 }
        val nonce = ByteArray(12) { 1 }
        val aad = byteArrayOf(1, 2, 3, 4)
        val pt = "fraypad".encodeToByteArray()

        val (ct, tag) = Crypto.aeadSeal(key, nonce, aad, pt)
        assertContentEquals(pt, Crypto.aeadOpen(key, nonce, aad, ct, tag))

        val badTag = tag.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(Crypto.aeadOpen(key, nonce, aad, ct, badTag))
    }

    @Test
    fun replayWindowAndPairingUriWork() {
        val win = Crypto.ReplayWindow()
        assertFalse(win.checkAndAccept(0L))
        assertTrue(win.checkAndAccept(5L))
        assertTrue(win.checkAndAccept(3L))
        assertFalse(win.checkAndAccept(5L))
        assertFalse(win.checkAndAccept(3L))
        assertTrue(win.checkAndAccept(70L))
        assertFalse(win.checkAndAccept(5L))

        val key = ByteArray(32) { it.toByte() }
        val uri = "fraypad://192.168.1.42:54321/${Crypto.encodeBase64Url(key)}"
        val parsed = Crypto.parsePairingUri(uri)
        assertNotNull(parsed)
        assertEquals("192.168.1.42:54321", parsed.address)
        assertContentEquals(key, parsed.key)
    }
}
