package com.v2ray.ang.ui.hardvpn

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.v2ray.ang.ui.hardvpn.data.WireGuardCrypto
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Software JCE keys do not enforce Android Keystore's caller-IV prohibition. */
@RunWith(AndroidJUnit4::class)
class WireGuardKeystoreTest {
    @Test
    fun randomizedKeystoreKeyCanEncryptAndDecryptVersionOneBlobs() {
        val alias = "hardvpn_import_test_${UUID.randomUUID()}"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .setKeySize(256)
                    .build()
            )
            val key = generator.generateKey()
            val plaintext = "synthetic configuration bytes".toByteArray(Charsets.UTF_8)
            val first = WireGuardCrypto.encrypt(key, plaintext)
            val second = WireGuardCrypto.encrypt(key, plaintext)
            assertFalse(first.contentEquals(second))
            assertArrayEquals(plaintext, WireGuardCrypto.decrypt(key, first))
            assertArrayEquals(plaintext, WireGuardCrypto.decrypt(key, second))
        } finally {
            store.deleteEntry(alias)
        }
    }
}
