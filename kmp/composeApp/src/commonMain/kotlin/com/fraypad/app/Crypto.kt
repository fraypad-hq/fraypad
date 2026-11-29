package com.fraypad.app

/**
 * Cryptographic helpers backed by BouncyCastle (`bcprov-jdk18on`),
 * 64-bit sliding replay window, and pairing URI helpers.
 */
object Crypto {
    val X25519_BASEPOINT = ByteArray(32).also { it[0] = 9 }

    fun aeadSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> =
        com.fraypad.app.aeadSeal(key, nonce, aad, plaintext)

    fun aeadOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray, tag: ByteArray): ByteArray? =
        com.fraypad.app.aeadOpen(key, nonce, aad, ct, tag)

    fun serverFingerprint(key: ByteArray): ByteArray = sha256(key).copyOfRange(0, 8)

    fun derivePairWrapKey(sharedSecret: ByteArray, pin: String): ByteArray {
        val prefix = "fraypad-pair-v1:".encodeToByteArray()
        val pinBytes = pin.encodeToByteArray()
        val input = ByteArray(prefix.size + sharedSecret.size + pinBytes.size)
        prefix.copyInto(input, 0)
        sharedSecret.copyInto(input, prefix.size)
        pinBytes.copyInto(input, prefix.size + sharedSecret.size)
        return sha256(input)
    }

    fun encodeBase64Url(bytes: ByteArray): String = base64UrlEncode(bytes)

    fun decodeBase64Url(str: String): ByteArray? = base64UrlDecode(str)

    data class PairingQr(val address: String, val key: ByteArray)

    fun parsePairingUri(raw: String): PairingQr? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("fraypad://")) return null
        val rest = trimmed.removePrefix("fraypad://")
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val address = rest.substring(0, slash)
        val keyStr = rest.substring(slash + 1)
        val key = decodeBase64Url(keyStr) ?: return null
        if (key.size != 32) return null
        return PairingQr(address, key)
    }

    class ReplayWindow {
        private var maxSeq: Long = 0L
        private var bitmap: Long = 0L

        fun reset() {
            maxSeq = 0L
            bitmap = 0L
        }

        fun checkAndAccept(seq: Long): Boolean {
            if (seq <= 0L) return false
            if (seq > maxSeq) {
                val shift = seq - maxSeq
                bitmap = if (shift >= 64L) 0L else bitmap shl shift.toInt()
                bitmap = bitmap or 1L
                maxSeq = seq
                return true
            }
            val diff = maxSeq - seq
            if (diff >= 64L) return false
            val mask = 1L shl diff.toInt()
            if ((bitmap and mask) != 0L) return false
            bitmap = bitmap or mask
            return true
        }
    }
}
