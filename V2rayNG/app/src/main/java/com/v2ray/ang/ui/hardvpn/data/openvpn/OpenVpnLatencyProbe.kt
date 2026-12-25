package com.v2ray.ang.ui.hardvpn.data.openvpn

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What a latency test needs of one server. Engine-side only: it holds the server's address. */
data class OpenVpnProbeTarget(val id: String, val config: OpenVpnConfig)

/** When a latency test starts by itself. Times are monotonic milliseconds. */
object OpenVpnPingSchedule {
    const val INTERVAL_MS = 3 * 60 * 60_000L

    /** Leaving the app for a moment, such as for a permission dialog, is not a new visit. */
    const val MIN_GAP_MS = 5 * 60_000L

    /** [lastRunAt] is the last finished test, or null; [openedAt] is when the app last came to the front. */
    fun isDue(lastRunAt: Long?, openedAt: Long, now: Long): Boolean {
        if (lastRunAt == null) return true
        val age = now - lastRunAt
        return age >= INTERVAL_MS || (openedAt > lastRunAt && age >= MIN_GAP_MS)
    }
}

/**
 * Measures the round trip from this device to OpenVPN servers, without the OpenVPN core:
 *  - TCP: the time to open a connection, if the server then answers an OpenVPN handshake. An open
 *    port alone proves nothing: a filtered or replaced server still accepts connections;
 *  - UDP: the time until the server answers the first packet of an OpenVPN handshake.
 *
 * A server that does not answer yields nothing, so no number is ever estimated.
 */
class OpenVpnLatencyProbe(
    private val timeoutMs: Int = 2_000,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Emits (server id, milliseconds) as answers arrive. [mayMeasure] is asked before and after
     * each server, because a tunnel that came up meanwhile would falsify the result.
     */
    fun measure(targets: List<OpenVpnProbeTarget>, mayMeasure: () -> Boolean): Flow<Pair<String, Long>> =
        channelFlow {
            val slots = Semaphore(PARALLEL_PROBES)
            targets.forEach { target ->
                launch {
                    slots.withPermit {
                        val latency = if (mayMeasure()) probe(target.config) else null
                        if (latency != null && mayMeasure()) send(target.id to latency)
                    }
                }
            }
        }.flowOn(dispatcher)

    /** Blocks for at most two timeouts plus a DNS lookup. */
    fun probe(config: OpenVpnConfig): Long? = try {
        // Resolved first, so the lookup is not counted as latency.
        val address = InetSocketAddress(InetAddress.getByName(config.host), config.port)
        if (config.protocol == "tcp") probeTcp(address, config) else probeUdp(address, config)
    } catch (_: IOException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun probeTcp(address: InetSocketAddress, config: OpenVpnConfig): Long? {
        val request = OpenVpnHandshakePacket.build(config) ?: return null
        return Socket().use { socket ->
            val startedAt = System.nanoTime()
            socket.connect(address, timeoutMs)
            val latency = elapsedMs(startedAt)
            // Over TCP every OpenVPN packet follows its length in two bytes.
            socket.getOutputStream().write(ByteBuffer.allocate(2 + request.size).putShort(request.size.toShort()).put(request).array())
            socket.soTimeout = timeoutMs
            val input = DataInputStream(socket.getInputStream())
            val length = input.readUnsignedShort()
            if (length > MAX_PACKET) return null
            val opcode = ByteArray(1).also { input.readFully(it) }
            latency.takeIf { OpenVpnHandshakePacket.isServerAnswer(opcode, length) }
        }
    }

    private fun probeUdp(address: InetSocketAddress, config: OpenVpnConfig): Long? {
        repeat(UDP_ATTEMPTS) {
            // A new handshake each time, so a late answer is never matched to a newer request.
            val request = OpenVpnHandshakePacket.build(config) ?: return null
            DatagramSocket().use { socket ->
                socket.connect(address)
                socket.soTimeout = timeoutMs
                val answer = DatagramPacket(ByteArray(MAX_PACKET), MAX_PACKET)
                val startedAt = System.nanoTime()
                socket.send(DatagramPacket(request, request.size))
                try {
                    socket.receive(answer)
                    val latency = elapsedMs(startedAt)
                    return if (OpenVpnHandshakePacket.isServerAnswer(answer.data, answer.length)) latency else null
                } catch (_: java.net.SocketTimeoutException) {
                    // One lost packet is common on mobile networks.
                }
            }
        }
        return null
    }

    private fun elapsedMs(startedAt: Long): Long =
        ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(1L)

    private companion object {
        const val PARALLEL_PROBES = 16
        const val UDP_ATTEMPTS = 2
        const val MAX_PACKET = 1_500
    }
}

/**
 * The client's first control packet (P_CONTROL_HARD_RESET_CLIENT_V2). Servers with a `tls-auth`
 * or `tls-crypt` key silently drop it unless it is protected with that key.
 */
internal object OpenVpnHandshakePacket {

    private const val CLIENT_RESET: Byte = (7 shl 3).toByte()
    private const val SERVER_RESET_OPCODE = 8
    private const val MIN_ANSWER = 14
    private const val STATIC_KEY_BYTES = 256
    private const val KEY_SET_BYTES = 128
    private const val HMAC_OFFSET = 64
    private const val TLS_CRYPT_KEY_BYTES = 32

    /** Null when the server expects a protection this probe does not implement. */
    fun build(config: OpenVpnConfig, nowSeconds: Int = (System.currentTimeMillis() / 1000L).toInt()): ByteArray? {
        val session = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val header = byteArrayOf(CLIENT_RESET) + session
        // No acknowledgements, control packet number 0.
        val body = ByteArray(5)
        val replayId = ByteBuffer.allocate(8).putInt(1).putInt(nowSeconds).array()

        if (block(config.text, "tls-crypt-v2") != null) return null
        block(config.text, "tls-crypt")?.let { text ->
            val key = parseStaticKey(text) ?: return null
            // Clients send with the second key set.
            val cipherKey = key.copyOfRange(KEY_SET_BYTES, KEY_SET_BYTES + TLS_CRYPT_KEY_BYTES)
            val macKey = key.copyOfRange(
                KEY_SET_BYTES + HMAC_OFFSET, KEY_SET_BYTES + HMAC_OFFSET + TLS_CRYPT_KEY_BYTES
            )
            val tag = hmac("HmacSHA256", macKey, header + replayId + body)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cipherKey, "AES"), IvParameterSpec(tag.copyOf(16)))
            return header + replayId + tag + cipher.doFinal(body)
        }
        block(config.text, "tls-auth")?.let { text ->
            val key = parseStaticKey(text) ?: return null
            val digest = directive(config.text, "auth") ?: "SHA1"
            val algorithm = "Hmac" + digest.uppercase(Locale.ROOT).replace("-", "")
            val offset = (if (directive(config.text, "key-direction") == "1") KEY_SET_BYTES else 0) + HMAC_OFFSET
            val macKey = key.copyOfRange(offset, offset + Mac.getInstance(algorithm).macLength)
            return header + hmac(algorithm, macKey, replayId + header + body) + replayId + body
        }
        return header + body
    }

    /** [data] needs only the first byte of a packet of [length] bytes. */
    fun isServerAnswer(data: ByteArray, length: Int): Boolean =
        length >= MIN_ANSWER && (data[0].toInt() and 0xFF) shr 3 == SERVER_RESET_OPCODE

    private fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance(algorithm).apply { init(SecretKeySpec(key, algorithm)) }.doFinal(data)

    /** Works on sanitized text, where every directive and tag has its own line. */
    private fun block(text: String, name: String): String? =
        text.substringAfter("\n<$name>\n", "").substringBefore("\n</$name>", "").ifEmpty { null }

    private fun directive(text: String, name: String): String? =
        text.lineSequence().firstOrNull { it.startsWith("$name ") }?.split(' ')?.getOrNull(1)

    private fun parseStaticKey(text: String): ByteArray? {
        val hex = text.lineSequence().map { it.trim() }
            .filter { line -> line.isNotEmpty() && line.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } }
            .joinToString("")
        if (hex.length != STATIC_KEY_BYTES * 2) return null
        return ByteArray(STATIC_KEY_BYTES) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
