package com.v2ray.ang.ui.hardvpn.data

/**
 * Pure, Android-free structural summary of a WireGuard / AmneziaWG
 * configuration text (wg-quick format).
 *
 * This is only a pre-import sanity check and metadata extractor (peer count,
 * AmneziaWG obfuscation parameter presence). The authoritative validation is
 * always the genuine AmneziaWG parser ([org.amnezia.awg.config.Config.parse])
 * inside [WireGuardEngine] at import and at connect time; nothing here
 * reimplements the engine, keys are never logged or shown by the UI layer,
 * and the raw text is stored exactly as the user provided it.
 */
object WireGuardConfigSupport {

    data class Summary(
        val peerCount: Int,
        val isAmnezia: Boolean,
        val error: String?,
    )

    private val AMNEZIA_KEYS = setOf(
        "jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
        "i1", "i2", "i3", "i4", "i5", "headerprotectionkey", "contentpaddingaddition",
        "maxhandshakeattempts", "keepalivetimeout", "rejectaftertime", "rekeyaftertime",
        "rekeytimeout", "randomtrailers", "disablecookies",
    )

    fun summarize(text: String): Summary {
        if (text.isBlank()) return Summary(0, false, "Configuration is empty")
        var inInterface = false
        var inPeer = false
        var seenInterface = false
        var peers = 0
        var hasPrivateKey = false
        var peerHasPublicKey = false
        var everyPeerHasPublicKey = true
        var anyPeerHasEndpoint = false
        var amnezia = false

        // A [Peer] section that never showed a PublicKey is invalid — for every
        // peer, not just the last one (the engine rejects such a config too, and
        // the pre-check exists to say which part is wrong).
        fun closePeer() {
            if (inPeer && !peerHasPublicKey) everyPeerHasPublicKey = false
        }

        for (rawLine in text.lineSequence()) {
            // Match Config.parse: '#' comments may follow section headers too.
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            when {
                line.equals("[Interface]", ignoreCase = true) -> {
                    closePeer()
                    inInterface = true; inPeer = false; seenInterface = true
                }
                line.equals("[Peer]", ignoreCase = true) -> {
                    closePeer()
                    inPeer = true; inInterface = false; peers++
                    peerHasPublicKey = false
                }
                else -> {
                    val key = line.substringBefore('=').trim().lowercase()
                    val value = line.substringAfter('=', "").trim()
                    if (value.isEmpty()) continue
                    when {
                        inInterface && key == "privatekey" -> hasPrivateKey = true
                        inInterface && key in AMNEZIA_KEYS -> amnezia = true
                        inPeer && key == "publickey" -> peerHasPublicKey = true
                        inPeer && key == "endpoint" -> anyPeerHasEndpoint = true
                    }
                }
            }
        }
        closePeer()

        val error = when {
            !seenInterface -> "Missing [Interface] section"
            !hasPrivateKey -> "Missing PrivateKey in [Interface]"
            peers == 0 -> "Missing [Peer] section"
            !everyPeerHasPublicKey -> "Missing PublicKey in [Peer]"
            // The engine allows a peer without an Endpoint (e.g. a LAN peer behind
            // the server), but a client configuration with no Endpoint anywhere can
            // never connect, so at least one peer must name its server.
            !anyPeerHasEndpoint -> "Missing Endpoint in [Peer]"
            else -> null
        }
        return Summary(peers, amnezia, error)
    }
}
