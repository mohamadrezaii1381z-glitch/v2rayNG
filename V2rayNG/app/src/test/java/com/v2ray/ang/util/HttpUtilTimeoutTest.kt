package com.v2ray.ang.util

import com.v2ray.ang.dto.UrlContentRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class HttpUtilTimeoutTest {

    private val loopback = InetAddress.getLoopbackAddress()

    private fun request(server: ServerSocket) = UrlContentRequest(
        url = "http://${loopback.hostAddress}:${server.localPort}/",
        timeout = 10_000,
        answerTimeout = 300,
    )

    @Test
    fun silentServerIsGivenUpBeforeTheReadLimit() {
        ServerSocket(0, 5, loopback).use { server ->
            val startedAt = System.nanoTime()
            assertThrows(IOException::class.java) { HttpUtil.getUrlContentWithUserAgent(request(server)) }
            assertTrue((System.nanoTime() - startedAt) / 1_000_000 < 5_000)
        }
    }

    @Test
    fun answerLimitDoesNotCutASlowDownload() {
        ServerSocket(0, 5, loopback).use { server ->
            thread(isDaemon = true) {
                server.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val output = client.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nab".toByteArray())
                    output.flush()
                    Thread.sleep(700)
                    output.write("cd".toByteArray())
                }
            }
            assertEquals("abcd", HttpUtil.getUrlContentWithUserAgent(request(server)))
        }
    }
}
