package com.lspledger.app.sync

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local AES-256-GCM + PBKDF2WithHmacSHA256 encryption for backup files & WebDAV uploads.
 * Binary format: [4 bytes magic "LSP1"][16 bytes salt][12 bytes iv][ciphertext + 16 bytes GCM tag]
 */
object BackupCrypto {

    private val MAGIC = byteArrayOf('L'.code.toByte(), 'S'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun encrypt(plainText: String, password: String): ByteArray {
        require(password.isNotEmpty()) { "加密密码不能为空" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }

        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        val out = ByteBuffer.allocate(MAGIC.size + SALT_LEN + IV_LEN + cipherBytes.size)
        out.put(MAGIC)
        out.put(salt)
        out.put(iv)
        out.put(cipherBytes)
        return out.array()
    }

    fun decrypt(data: ByteArray, password: String): String {
        require(password.isNotEmpty()) { "解密密码不能为空" }
        require(data.size > MAGIC.size + SALT_LEN + IV_LEN + 16) { "备份文件格式无效或已损坏" }

        val buf = ByteBuffer.wrap(data)
        val magic = ByteArray(MAGIC.size).also { buf.get(it) }
        require(magic.contentEquals(MAGIC)) { "不是有效的 LspLedger 加密备份文件" }

        val salt = ByteArray(SALT_LEN).also { buf.get(it) }
        val iv = ByteArray(IV_LEN).also { buf.get(it) }
        val cipherBytes = ByteArray(buf.remaining()).also { buf.get(it) }

        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, Charsets.UTF_8)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val keyBytes = factory.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
