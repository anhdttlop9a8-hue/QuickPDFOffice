package com.tuananh.quickpdf.engine

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Standard PDF 1.4/1.5 RC4-128 Encryption (/Filter /Standard /V 2 /R 3 /Length 128).
 * Compatible with Adobe Acrobat, Chrome, Google Drive, Apple Preview, and Android viewers.
 */
class PdfCrypto(
    userPassword: String,
    ownerPassword: String,
    val permissions: Int = -3904 // Allow print & copy, standard R3 bits
) {
    val fileId: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val oValue: ByteArray
    val uValue: ByteArray
    private val encryptionKey: ByteArray

    init {
        val owner = ownerPassword.ifEmpty { userPassword }
        oValue = computeO(userPassword, owner)
        encryptionKey = computeEncryptionKey(userPassword, oValue, permissions, fileId)
        uValue = computeU(encryptionKey, fileId)
    }

    fun encryptObject(objNum: Int, genNum: Int, data: ByteArray): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        md5.update(encryptionKey)
        md5.update(byteArrayOf(
            (objNum and 0xFF).toByte(),
            ((objNum shr 8) and 0xFF).toByte(),
            ((objNum shr 16) and 0xFF).toByte(),
            (genNum and 0xFF).toByte(),
            ((genNum shr 8) and 0xFF).toByte()
        ))
        val digest = md5.digest()
        val keyLen = minOf(encryptionKey.size + 5, 16)
        return rc4(digest.copyOf(keyLen), data)
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun padPassword(pwd: String): ByteArray {
        val raw = pwd.toByteArray(Charsets.ISO_8859_1)
        val out = ByteArray(32)
        val len = minOf(raw.size, 32)
        System.arraycopy(raw, 0, out, 0, len)
        if (len < 32) {
            System.arraycopy(PADDING, 0, out, len, 32 - len)
        }
        return out
    }

    private fun computeO(userPwd: String, ownerPwd: String): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        var hash = md5.digest(padPassword(ownerPwd))
        repeat(50) {
            md5.reset()
            hash = md5.digest(hash)
        }
        val key = hash.copyOf(16)
        var result = rc4(key, padPassword(userPwd))
        for (i in 1..19) {
            val iterKey = ByteArray(16) { idx -> (key[idx].toInt() xor i).toByte() }
            result = rc4(iterKey, result)
        }
        return result
    }

    private fun computeEncryptionKey(
        userPwd: String,
        oVal: ByteArray,
        p: Int,
        id: ByteArray
    ): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        md5.update(padPassword(userPwd))
        md5.update(oVal)
        md5.update(byteArrayOf(
            (p and 0xFF).toByte(),
            ((p shr 8) and 0xFF).toByte(),
            ((p shr 16) and 0xFF).toByte(),
            ((p shr 24) and 0xFF).toByte()
        ))
        md5.update(id)
        var hash = md5.digest()
        repeat(50) {
            md5.reset()
            hash = md5.digest(hash.copyOf(16))
        }
        return hash.copyOf(16)
    }

    private fun computeU(key: ByteArray, id: ByteArray): ByteArray {
        val md5 = MessageDigest.getInstance("MD5")
        md5.update(PADDING)
        md5.update(id)
        val digest = md5.digest()
        var result = rc4(key, digest)
        for (i in 1..19) {
            val iterKey = ByteArray(key.size) { idx -> (key[idx].toInt() xor i).toByte() }
            result = rc4(iterKey, result)
        }
        val out = ByteArray(32)
        System.arraycopy(result, 0, out, 0, 16)
        return out
    }

    private fun rc4(key: ByteArray, input: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
        }
        val out = ByteArray(input.size)
        var i = 0
        j = 0
        for (k in input.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
            val keystream = s[(s[i] + s[j]) and 0xFF]
            out[k] = (input[k].toInt() xor keystream).toByte()
        }
        return out
    }

    companion object {
        private val PADDING = byteArrayOf(
            0x28, 0xBF.toByte(), 0x4E, 0x5E, 0x4E, 0x75, 0x8A.toByte(), 0x41,
            0x64, 0x00, 0x4E, 0x56, 0xFF.toByte(), 0xFA.toByte(), 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6.toByte(), 0xD0.toByte(), 0x68, 0x3E, 0x80.toByte(),
            0x2F, 0x0C, 0xA9.toByte(), 0xFE.toByte(), 0x64, 0x53, 0x69, 0x7A
        )
    }
}
