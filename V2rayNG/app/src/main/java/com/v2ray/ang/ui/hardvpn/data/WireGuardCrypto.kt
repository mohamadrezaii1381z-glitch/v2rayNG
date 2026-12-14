package com.v2ray.ang.ui.hardvpn.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256/GCM encryption for imported WireGuard configurations at rest.
 *
 * The data key never leaves the Android Keystore (see [AndroidKeystoreKeyProvider]);
 * this object is the pure JCE core so the format can be unit-tested on the JVM with
 * a software-generated key. Blob format: 1 version byte, 12-byte random IV, then
 * the GCM ciphertext (which embeds its own authentication tag). Any tampering or
 * truncation makes decryption throw — callers must treat that as "unavailable",
 * never fall back to using the bytes as a configuration.
 */
object WireGuardCrypto {
    private const val VERSION: Byte = 1
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun encrypt(key: SecretKey, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Android Keystore keys require randomized encryption by default. Supplying
        // an IV here is rejected even if it came from SecureRandom. Let the
        // provider generate it; retain the existing version-1 on-disk format.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unsupported GCM IV length" }
        val ciphertext = cipher.doFinal(plaintext)
        return byteArrayOf(VERSION) + iv + ciphertext
    }

    /** @throws Exception on wrong key, tampered/truncated blob or unknown version. */
    fun decrypt(key: SecretKey, blob: ByteArray): ByteArray {
        require(blob.size > 1 + IV_BYTES) { "blob too short" }
        require(blob[0] == VERSION) { "unknown blob version" }
        val iv = blob.copyOfRange(1, 1 + IV_BYTES)
        val ciphertext = blob.copyOfRange(1 + IV_BYTES, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    fun isEncryptedBlob(blob: ByteArray): Boolean =
        blob.isNotEmpty() && blob[0] == VERSION
}

/**
 * Provides the AES key for [WireGuardCrypto], generated and held inside the
 * Android Keystore so the key material is non-exportable. Created lazily on
 * first WireGuard import.
 */
object AndroidKeystoreKeyProvider {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "hardvpn_wireguard_config_key"

    fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
