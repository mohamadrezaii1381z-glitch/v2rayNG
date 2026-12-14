package com.v2ray.ang.ui.hardvpn

import org.amnezia.awg.config.BadConfigException
import org.amnezia.awg.config.Config
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

/**
 * Parser compatibility against the genuine AmneziaWG engine parser
 * (org.amnezia.awg.config.Config from the pinned tunnel AAR): imported
 * configurations are validated by this exact parser before saving, and no
 * AmneziaWG parameter may be dropped on the way through.
 */
class WireGuardParserCompatibilityTest {

    private fun parse(text: String): Config =
        Config.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

    private val amneziaConfig = """
        [Interface]
        PrivateKey = AAAABBBBCCCCDDDDEEEEFFFFGGGGHHHHIIIIJJJJKK0=
        Address = 10.0.0.2/32
        DNS = 1.1.1.1
        Jc = 4
        Jmin = 40
        Jmax = 70
        S1 = 15
        S2 = 16
        H1 = 123456789
        H2 = 234567890
        H3 = 345678901
        H4 = 456789012

        [Peer]
        PublicKey = ZZZZYYYYXXXXWWWWVVVVUUUUTTTTSSSSRRRRQQQQPP0=
        Endpoint = vpn.example.com:51820
        AllowedIPs = 0.0.0.0/0
        PersistentKeepalive = 25
    """.trimIndent()

    @Test
    fun amneziaParametersSurviveParseAndSerialize() {
        val config = parse(amneziaConfig)
        assertEquals(1, config.peers.size)
        val quick = config.toAwgQuickString()
        for (expected in listOf(
            "Jc = 4", "Jmin = 40", "Jmax = 70",
            "S1 = 15", "S2 = 16",
            "H1 = 123456789", "H2 = 234567890", "H3 = 345678901", "H4 = 456789012",
        )) {
            assertTrue(quick.contains(expected), "missing after round-trip: $expected")
        }
        // Re-parsing the serialized form must be stable.
        assertEquals(config, parse(quick))
    }

    @Test
    fun plainWireGuardConfigParses() {
        val plain = amneziaConfig.lines()
            .filterNot { it.trim().matches(Regex("(Jc|Jmin|Jmax|S1|S2|H1|H2|H3|H4) = .*")) }
            .joinToString("\n")
        val config = parse(plain)
        assertEquals(1, config.peers.size)
    }

    @Test
    fun generatedDualStackProfileParsesAndPersistsWithoutLosingFields() {
        // Synthetic keys only. Same field structure as normal generated AWG profiles.
        val text = """
            # Generated AmneziaWG Config
            [Interface] # interface comment
            PrivateKey = AAAABBBBCCCCDDDDEEEEFFFFGGGGHHHHIIIIJJJJKK0=
            Address = 172.16.0.2/32, 2001:db8::2/128
            DNS = 1.1.1.1, 1.0.0.1, 2606:4700:4700::1111, 2606:4700:4700::1001
            MTU = 1280
            Jc = 3
            Jmin = 1
            Jmax = 3
            S1 = 0
            S2 = 0
            H1 = 1
            H2 = 2
            H3 = 3
            H4 = 4

            [Peer] # peer comment
            PublicKey = ZZZZYYYYXXXXWWWWVVVVUUUUTTTTSSSSRRRRQQQQPP0=
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = 192.0.2.1:5279
        """.trimIndent().replace("\n", "\r\n")
        val summary = com.v2ray.ang.ui.hardvpn.data.WireGuardConfigSupport.summarize(text)
        assertEquals(null, summary.error)
        assertTrue(summary.isAmnezia)
        val parsed = parse(text)
        assertEquals(2, parsed.`interface`.addresses.size)
        assertEquals(4, parsed.`interface`.dnsServers.size)
        assertEquals(parsed, parse(parsed.toAwgQuickString()))
        val uapi = parsed.toAwgUserspaceString().lines()
        for (field in listOf("jc=3", "jmin=1", "jmax=3", "s1=0", "s2=0", "h1=1", "h2=2", "h3=3", "h4=4")) {
            assertTrue(field in uapi)
        }
        val dir = java.nio.file.Files.createTempDirectory("awg-import").toFile()
        try {
            val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = com.v2ray.ang.ui.hardvpn.data.WireGuardConfigStore(dir) { key }
            store.save("generated", text)
            assertEquals(text, store.load("generated"))
            assertEquals(parsed, parse(requireNotNull(store.load("generated"))))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun optionalModernAmneziaFieldsSurviveOfficialParserAndNativeSerialization() {
        val fields = listOf(
            "I1 = <b 0x01020304>", "I2 = <b 0x05060708>", "I3 = <b 0x090a0b0c>",
            "I4 = <b 0x0d0e0f10>", "I5 = <b 0x11121314>",
            "ContentPaddingAddition = 16", "MaxHandshakeAttempts = 10",
            "KeepaliveTimeout = 10", "RejectAfterTime = 180", "RekeyAfterTime = 120",
            "RekeyTimeout = 5", "RandomTrailers = true", "DisableCookies = true",
        )
        for ((count, min, max) in listOf(Triple(3, 1, 3), Triple(5, 10, 40), Triple(7, 12, 48))) {
            val text = amneziaConfig.replace("Jc = 4", "Jc = $count")
                .replace("Jmin = 40", "Jmin = $min").replace("Jmax = 70", "Jmax = $max")
                .replace("[Peer]", fields.joinToString("\n") + "\n\n[Peer]")
            val parsed = parse(text)
            assertEquals(parsed, parse(parsed.toAwgQuickString()))
            val native = parsed.toAwgUserspaceString()
            for (key in listOf("i1", "i2", "i3", "i4", "i5", "content_padding_addition",
                "max_handshake_attempts", "keepalive_timeout", "reject_after_time",
                "rekey_after_time", "rekey_timeout", "random_trailers", "disable_cookies")) {
                assertTrue(native.lines().any { it.startsWith("$key=") }, "missing native field: $key")
            }
        }
    }

    @Test
    fun invalidConfigsAreRejectedByTheEngineParser() {
        assertThrows(BadConfigException::class.java) {
            parse("[Interface]\nAddress = 10.0.0.2/32\n")
        }
        assertThrows(Exception::class.java) {
            parse("[Interface]\nPrivateKey = not-a-key\n[Peer]\nPublicKey = x\n")
        }
    }
}
