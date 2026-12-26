package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.hardvpn.data.isMissingEncryptionError
import com.v2ray.ang.ui.hardvpn.data.lacksRequiredEncryption
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TransportSecurityTest {

    @Test
    fun openServersOnTheInternetAreRefused() {
        assertTrue(lacksRequiredEncryption(EConfigType.VLESS, null, "none", "203.0.113.5"))
        assertTrue(lacksRequiredEncryption(EConfigType.VLESS, "none", null, "server.example.org"))
        assertTrue(lacksRequiredEncryption(EConfigType.TROJAN, null, null, "server.example.org"))
    }

    @Test
    fun encryptedOtherAndPrivateServersAreKept() {
        assertFalse(lacksRequiredEncryption(EConfigType.VLESS, "tls", "none", "203.0.113.5"))
        assertFalse(lacksRequiredEncryption(EConfigType.VLESS, "reality", "none", "203.0.113.5"))
        assertFalse(lacksRequiredEncryption(EConfigType.VLESS, null, "mlkem768x25519plus.native.0rtt.x", "203.0.113.5"))
        assertFalse(lacksRequiredEncryption(EConfigType.VMESS, null, "auto", "203.0.113.5"))
        assertFalse(lacksRequiredEncryption(EConfigType.VLESS, null, "none", "192.168.1.5"))
        assertFalse(lacksRequiredEncryption(EConfigType.VLESS, null, "none", "nas.local"))
    }

    @Test
    fun theCoreRefusalIsRecognised() {
        assertTrue(
            isMissingEncryptionError(
                "failed to build outbound > vless without TLS or other encryption is prohibited unless " +
                        "the server address is a private IP or domain"
            )
        )
        assertFalse(isMissingEncryptionError("connection refused"))
    }
}
