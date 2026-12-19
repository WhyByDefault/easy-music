package app.easymusic.android.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface ByteCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

/**
 * 基于 AndroidKeyStore（API 26+）的设备绑定 AES-256-GCM 加密器，零第三方依赖。
 * 密文格式：[1B version=1][1B ivLen][ivBytes][ciphertext + 128-bit GCM tag]
 */
class AndroidKeyStoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : ByteCipher {
    private val keyLock = Any()

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv != null && iv.isNotEmpty() && iv.size <= 32) { "invalid GCM IV" }
        val encrypted = cipher.doFinal(plaintext)
        val out = ByteArray(2 + iv.size + encrypted.size)
        out[0] = FORMAT_VERSION
        out[1] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 2, iv.size)
        System.arraycopy(encrypted, 0, out, 2 + iv.size, encrypted.size)
        return out
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < 2 + 12 + 16) {
            throw GeneralSecurityException("ciphertext truncated")
        }
        if (ciphertext[0] != FORMAT_VERSION) {
            throw GeneralSecurityException("unsupported ciphertext version")
        }
        val ivLen = ciphertext[1].toInt() and 0xFF
        if (ivLen < 12 || ciphertext.size <= 2 + ivLen + 16) {
            throw GeneralSecurityException("invalid IV length")
        }
        val iv = ciphertext.copyOfRange(2, 2 + ivLen)
        val body = ciphertext.copyOfRange(2 + ivLen, ciphertext.size)
        val secretKey = loadExistingKey()
            ?: throw GeneralSecurityException("keystore key missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(body)
    }

    private fun loadExistingKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        val entry = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        return entry?.secretKey
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        loadExistingKey()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "app.easymusic.android.credentials.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_VERSION: Byte = 1
        const val GCM_TAG_BITS = 128
    }
}
