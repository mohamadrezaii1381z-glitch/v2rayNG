package com.v2ray.ang.ui.hardvpn.data.openvpn

import java.util.Locale

/** Why a downloaded OpenVPN configuration cannot be offered to users. */
enum class OpenVpnRejection {
    NoRemote,
    NoServerAuthentication,
    NeedsCredentials,
    ExternalFile,
    UnsupportedMode,
    Malformed,
}

/** An accepted configuration, rebuilt from allowlisted directives only. */
data class OpenVpnConfig(
    val text: String,
    val host: String,
    val port: Int,
    val protocol: String,
    val username: String? = null,
    val password: String? = null,
)

sealed interface OpenVpnSanitizeResult {
    data class Accepted(val config: OpenVpnConfig) : OpenVpnSanitizeResult
    data class Rejected(val reason: OpenVpnRejection) : OpenVpnSanitizeResult
}

/**
 * Turns an untrusted `.ovpn` text into a self-contained client profile.
 *
 * Feeds are third-party input, so the output is rebuilt from an allowlist instead of having
 * known-bad lines removed: scripts, plugins, management sockets, file paths and local routing
 * overrides can never reach the engine. A profile that cannot work or cannot be trusted without
 * a removed directive is rejected as a whole rather than silently weakened.
 */
object OpenVpnConfigSanitizer {

    private const val DEFAULT_PORT = 1194
    private const val MAX_CONFIG_CHARS = 64 * 1024

    private val ALLOWED_DIRECTIVES = setOf(
        "client", "tls-client", "pull", "dev", "dev-type", "nobind", "float",
        "cipher", "data-ciphers", "data-ciphers-fallback", "ncp-ciphers", "auth",
        "remote-cert-tls", "verify-x509-name", "tls-version-min", "tls-cipher",
        "tls-ciphersuites", "key-direction", "reneg-sec", "keepalive", "ping",
        "ping-restart", "comp-lzo", "compress", "tun-mtu", "mssfix",
        "explicit-exit-notify", "remote-random", "persist-key", "persist-tun",
        "resolv-retry", "topology",
    )

    private val ALLOWED_BLOCKS = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "extra-certs",
    )

    /** Dropping one of these would leave a profile that can never connect as intended. */
    private val UNSUPPORTED_DIRECTIVES = setOf(
        "secret", "fragment", "http-proxy", "socks-proxy", "pkcs11-id", "static-challenge",
        "server", "mode", "tls-server",
    )

    private val FILE_DIRECTIVES = ALLOWED_BLOCKS + "pkcs12"

    fun sanitize(raw: String): OpenVpnSanitizeResult {
        if (raw.length > MAX_CONFIG_CHARS) return reject(OpenVpnRejection.Malformed)

        val directives = ArrayList<String>()
        val blocks = LinkedHashMap<String, String>()
        val remotes = ArrayList<Remote>()
        var defaultPort = DEFAULT_PORT
        var defaultProtocol = "udp"
        var credentialsRequired = false
        var credentials: Pair<String, String>? = null

        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var index = 0
        while (index < lines.size) {
            val line = lines[index++].trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue

            if (line.startsWith("<") && line.endsWith(">")) {
                val name = line.substring(1, line.length - 1).trim().lowercase(Locale.ROOT)
                val body = ArrayList<String>()
                var closed = false
                while (index < lines.size) {
                    val inner = lines[index++].trim()
                    if (inner.equals("</$name>", ignoreCase = true)) {
                        closed = true
                        break
                    }
                    body.add(inner)
                }
                if (!closed) return reject(OpenVpnRejection.Malformed)
                when (name) {
                    in ALLOWED_BLOCKS -> blocks[name] = body.joinToString("\n").trim()
                    "auth-user-pass" -> {
                        val values = body.filter { it.isNotEmpty() }
                        if (values.size < 2) return reject(OpenVpnRejection.NeedsCredentials)
                        credentials = values[0] to values[1]
                    }
                    // Per-remote sections carry their own proxy/transport rules.
                    "connection" -> return reject(OpenVpnRejection.UnsupportedMode)
                    else -> Unit
                }
                continue
            }

            val tokens = line.split(WHITESPACE)
            val name = tokens[0].removePrefix("--").lowercase(Locale.ROOT)
            when {
                name == "remote" -> {
                    val host = tokens.getOrNull(1) ?: return reject(OpenVpnRejection.Malformed)
                    if (!HOST.matches(host)) return reject(OpenVpnRejection.Malformed)
                    val port = tokens.getOrNull(2)?.let {
                        parsePort(it) ?: return reject(OpenVpnRejection.Malformed)
                    }
                    val protocol = tokens.getOrNull(3)?.let {
                        parseProtocol(it) ?: return reject(OpenVpnRejection.UnsupportedMode)
                    }
                    remotes.add(Remote(host, port, protocol))
                }

                name == "port" || name == "rport" ->
                    defaultPort = parsePort(tokens.getOrNull(1))
                        ?: return reject(OpenVpnRejection.Malformed)

                name == "proto" ->
                    defaultProtocol = parseProtocol(tokens.getOrNull(1))
                        ?: return reject(OpenVpnRejection.UnsupportedMode)

                name == "auth-user-pass" -> {
                    if (tokens.size > 1) return reject(OpenVpnRejection.ExternalFile)
                    credentialsRequired = true
                }

                name in UNSUPPORTED_DIRECTIVES -> return reject(OpenVpnRejection.UnsupportedMode)

                // "ca [inline]" is the legacy marker for a <ca> block; anything else is a path.
                name in FILE_DIRECTIVES ->
                    if (tokens.getOrNull(1) != "[inline]") {
                        return reject(OpenVpnRejection.ExternalFile)
                    }

                name in ALLOWED_DIRECTIVES -> {
                    // Android VpnService only provides layer-3 (tun) interfaces.
                    if ((name == "dev" || name == "dev-type") &&
                        tokens.getOrNull(1)?.startsWith("tun", ignoreCase = true) != true
                    ) return reject(OpenVpnRejection.UnsupportedMode)
                    directives.add((listOf(name) + tokens.drop(1)).joinToString(" "))
                }

                else -> Unit
            }
        }

        val first = remotes.firstOrNull() ?: return reject(OpenVpnRejection.NoRemote)
        // Without a CA the client would accept any server that answers.
        if (blocks["ca"].isNullOrEmpty()) return reject(OpenVpnRejection.NoServerAuthentication)
        if (credentialsRequired && credentials == null) {
            return reject(OpenVpnRejection.NeedsCredentials)
        }

        val text = buildString {
            if (directives.none { it == "client" }) appendLine("client")
            directives.distinct().forEach { appendLine(it) }
            if (directives.none { it.startsWith("dev ") }) appendLine("dev tun")
            remotes.forEach {
                appendLine("remote ${it.host} ${it.port ?: defaultPort} ${it.protocol ?: defaultProtocol}")
            }
            // A profile without this would report Connected while traffic bypasses the tunnel.
            appendLine("redirect-gateway def1")
            if (credentials != null) appendLine("auth-user-pass")
            blocks.forEach { (name, body) ->
                appendLine("<$name>")
                appendLine(body)
                appendLine("</$name>")
            }
        }
        return OpenVpnSanitizeResult.Accepted(
            OpenVpnConfig(
                text = text,
                host = first.host,
                port = first.port ?: defaultPort,
                protocol = first.protocol ?: defaultProtocol,
                username = credentials?.first,
                password = credentials?.second,
            )
        )
    }

    private data class Remote(val host: String, val port: Int?, val protocol: String?)

    private fun reject(reason: OpenVpnRejection) = OpenVpnSanitizeResult.Rejected(reason)

    private fun parsePort(value: String?): Int? = value?.toIntOrNull()?.takeIf { it in 1..65535 }

    private fun parseProtocol(value: String?): String? = when (value?.lowercase(Locale.ROOT)) {
        "udp", "udp4", "udp6" -> "udp"
        "tcp", "tcp4", "tcp6", "tcp-client", "tcp4-client", "tcp6-client" -> "tcp"
        else -> null
    }

    private val WHITESPACE = Regex("\\s+")
    private val HOST = Regex("[A-Za-z0-9._:-]{1,253}")
}
