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
        Config.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))).also {
            com.v2ray.ang.ui.hardvpn.data.WireGuardBackendValidation.validate(it)
        }

    // KeyPair in the pinned engine has no equals(), so two separately parsed Configs are never
    // equal. Compare everything they serialize to, in both the quick and the native form.
    private fun assertSameConfig(expected: Config, actual: Config) {
        assertEquals(expected.toAwgQuickString(), actual.toAwgQuickString())
        assertEquals(expected.toAwgUserspaceString(), actual.toAwgUserspaceString())
    }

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
        assertSameConfig(config, parse(quick))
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
        assertSameConfig(parsed, parse(parsed.toAwgQuickString()))
        val uapi = parsed.toAwgUserspaceString().lines()
        // Official Android setters represent zero padding as Optional.empty;
        // omission is native zero. Original S1/S2 lines remain in encrypted text.
        assertEquals(0, parsed.`interface`.initPacketJunkSize.orElse(0))
        assertEquals(0, parsed.`interface`.responsePacketJunkSize.orElse(0))
        for (field in listOf("jc=3", "jmin=1", "jmax=3", "h1=1", "h2=2", "h3=3", "h4=4")) {
            assertTrue(field in uapi)
        }
        val dir = java.nio.file.Files.createTempDirectory("awg-import").toFile()
        try {
            val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = com.v2ray.ang.ui.hardvpn.data.WireGuardConfigStore(dir) { key }
            store.save("generated", text)
            assertEquals(text, store.load("generated"))
            assertSameConfig(parsed, parse(requireNotNull(store.load("generated"))))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun optionalModernAmneziaFieldsSurviveOfficialParserAndNativeSerialization() {
        // Generator index.html: AMNEZIA15_SETS[4].i2, copied exactly.
        // I3-I5 presets are empty; their editable inputs accept this same chain grammar.
        // Go obf.go/newBytesObf/newRandObf implement <b 0xHEX><r LENGTH>.
        val chain = "<b 0x7b2ae6fc5944ff7892><r 53>"
        val fields = listOf(
            "S3 = 8", "S4 = 16",
            "I1 = $chain", "I2 = $chain", "I3 = $chain", "I4 = $chain", "I5 = $chain",
            // Exact generator 3.0 defaults and 3.1 output spelling.
            "ContentPaddingAddition = 27-97", "MaxHandshakeAttempts = 18-26",
            "KeepaliveTimeout = 9-16", "RejectAfterTime = 171-196", "RekeyAfterTime = 116-131",
            "RekeyTimeout = 6-9", "RandomTrailers = on", "DisableCookies = on",
        )
        for ((count, min, max) in listOf(Triple(3, 1, 3), Triple(5, 10, 40), Triple(7, 12, 48))) {
            val text = amneziaConfig.replace("Jc = 4", "Jc = $count")
                .replace("Jmin = 40", "Jmin = $min").replace("Jmax = 70", "Jmax = $max")
                .replace("[Peer]", fields.joinToString("\n") + "\n\n[Peer]")
            val parsed = parse(text)
            val iface = parsed.`interface`
            assertEquals(count, iface.junkPacketCount.get())
            assertEquals(min, iface.junkPacketMinSize.get())
            assertEquals(max, iface.junkPacketMaxSize.get())
            assertEquals(8, iface.cookieReplyPacketJunkSize.get())
            assertEquals(16, iface.transportPacketJunkSize.get())
            for (value in listOf(iface.specialJunkI1, iface.specialJunkI2, iface.specialJunkI3,
                iface.specialJunkI4, iface.specialJunkI5)) assertEquals(chain, value.get())
            assertEquals("27-97", iface.contentPaddingAddition.get())
            assertEquals("18-26", iface.maxHandshakeAttempts.get())
            assertEquals("9-16", iface.keepaliveTimeout.get())
            assertEquals("171-196", iface.rejectAfterTime.get())
            assertEquals("116-131", iface.rekeyAfterTime.get())
            assertEquals("6-9", iface.rekeyTimeout.get())
            assertEquals("on", iface.randomTrailers.get())
            assertEquals("on", iface.disableCookies.get())
            val quick = parsed.toAwgQuickString()
            for (field in fields) assertTrue(field in quick.lines(), "lost quick field: $field")
            assertSameConfig(parsed, parse(quick))
            val native = parsed.toAwgUserspaceString().lines()
            for (field in listOf("jc=$count", "jmin=$min", "jmax=$max", "s3=8", "s4=16",
                "i1=$chain", "i2=$chain", "i3=$chain", "i4=$chain", "i5=$chain",
                "content_padding_addition=27-97", "max_handshake_attempts=18-26",
                "keepalive_timeout=9-16", "reject_after_time=171-196", "rekey_after_time=116-131",
                "rekey_timeout=6-9", "random_trailers=1", "disable_cookies=1")) {
                assertTrue(field in native, "missing or changed native field: $field")
            }
        }
    }

    @Test
    fun headerRangesPreserveExactValuesInModelQuickAndUapi() {
        // Pinned Go README: decimal uint32 scalar or x-y with x <= y.
        // The generator emits scalar defaults; ranges are an official backend extension.
        for (headers in listOf(
            listOf("1", "2", "3", "4"),
            listOf("123-456", "1000-1999", "2000-2999", "3000-3999"),
            listOf("4294967295", "1000-1000", "2000-2999", "3000"),
        )) {
            var text = amneziaConfig
            for ((index, old) in listOf("123456789", "234567890", "345678901", "456789012").withIndex()) {
                text = text.replace("H${index + 1} = $old", "H${index + 1} = ${headers[index]}")
            }
            val config = parse(text)
            val iface = config.`interface`
            assertEquals(headers, listOf(iface.initPacketMagicHeader.get(), iface.responsePacketMagicHeader.get(),
                iface.underloadPacketMagicHeader.get(), iface.transportPacketMagicHeader.get()))
            for ((index, value) in headers.withIndex()) {
                assertTrue("H${index + 1} = $value" in config.toAwgQuickString().lines())
                assertTrue("h${index + 1}=$value" in config.toAwgUserspaceString().lines())
            }
            assertSameConfig(config, parse(config.toAwgQuickString()))
        }
    }

    @Test
    fun headerProtectionKeyUsesBase64InQuickAndHexInNativeConfig() {
        // Not emitted by the generator. Official support requires all S paddings >=12.
        val synthetic = ByteArray(32) { it.toByte() }
        val base64 = java.util.Base64.getEncoder().encodeToString(synthetic)
        val hex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        val text = amneziaConfig.replace("[Peer]",
            "S3 = 16\nS4 = 16\nHeaderProtectionKey = $base64\n\n[Peer]")
        val config = parse(text)
        assertEquals(base64, config.`interface`.headerProtectionKey.get().toBase64())
        assertEquals(hex, config.`interface`.headerProtectionKey.get().toHex())
        assertTrue("HeaderProtectionKey = $base64" in config.toAwgQuickString().lines())
        assertTrue("header_protection_key=$hex" in config.toAwgUserspaceString().lines())
        assertSameConfig(config, parse(config.toAwgQuickString()))
    }

    @Test
    fun malformedBackendValuesAreRejectedAfterOfficialParsingBeforePersistence() {
        fun withField(field: String) = amneziaConfig.replace("[Peer]", "$field\n\n[Peer]")
        for (name in listOf("H1", "H2", "H3", "H4", "ContentPaddingAddition", "MaxHandshakeAttempts",
            "KeepaliveTimeout", "RejectAfterTime", "RekeyAfterTime", "RekeyTimeout")) {
            for (bad in listOf("-1", "4294967296", "9999999999999999999999999", "10-9", "1-2-3", "1-", "x")) {
                assertThrows(IllegalArgumentException::class.java) { parse(withField("$name = $bad")) }
            }
        }
        for (slot in 1..5) for (bad in listOf("<>", "<b>", "<b 0x1>", "<b 0xzz>",
            "<r x>", "<r -1>", "<rc>", "<rd 2147483648>", "<dz x>", "<unknown 1>", "<t")) {
            assertThrows(IllegalArgumentException::class.java) { parse(withField("I$slot = $bad")) }
        }
        assertThrows(IllegalArgumentException::class.java) { parse(withField("H2 = 123456789")) }
        assertThrows(IllegalArgumentException::class.java) { parse(withField("S4 = 65536")) }
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        assertThrows(IllegalArgumentException::class.java) { parse(withField("HeaderProtectionKey = $key")) }
    }

    @Test
    fun allTimingAndPaddingRangesAcceptScalarBoundariesWithoutRewriting() {
        for (name in listOf("ContentPaddingAddition", "MaxHandshakeAttempts", "KeepaliveTimeout",
            "RejectAfterTime", "RekeyAfterTime", "RekeyTimeout")) {
            for (value in listOf("0", "4294967295", "1-1", "0-4294967295")) {
                val config = parse(amneziaConfig.replace("[Peer]", "$name = $value\n\n[Peer]"))
                assertTrue("$name = $value" in config.toAwgQuickString().lines())
                assertSameConfig(config, parse(config.toAwgQuickString()))
            }
        }
    }

    @Test
    fun nativeChainPermissivenessAndAllEightTagsArePreserved() {
        // Go newObfChain scans tags, ignores text outside them and extra words;
        // t/d/ds builders ignore their argument. Preserve those upstream choices.
        val chain = "prefix<b 0xAbCd extra><r +3><rc 0><rd 2><t ignored><d><ds><dz 2>suffix"
        for (slot in 1..5) {
            val config = parse(amneziaConfig.replace("[Peer]", "I$slot = $chain\n\n[Peer]"))
            assertTrue("i$slot=$chain" in config.toAwgUserspaceString().lines())
            assertSameConfig(config, parse(config.toAwgQuickString()))
        }
        // No '<' means no chain in upstream, not a parse error.
        val ignored = parse(amneziaConfig.replace("[Peer]", "I1 = ignored text\n\n[Peer]"))
        assertEquals("ignored text", ignored.`interface`.specialJunkI1.get())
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
