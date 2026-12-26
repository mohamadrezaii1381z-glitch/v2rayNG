package com.v2ray.ang.ui.hardvpn.openvpn

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfigSanitizer
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnFeedParser
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnRefreshDecision
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnRejection
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSanitizeResult
import com.v2ray.ang.ui.hardvpn.data.openvpn.decideOpenVpnRefresh
import com.v2ray.ang.ui.hardvpn.data.openvpn.isOpenVpnListOverdue
import com.v2ray.ang.ui.hardvpn.data.openvpn.refreshOpenVpnByRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.util.Base64

class OpenVpnFeedTest {

    private val ca = "<ca>\nCERTDATA\n</ca>"

    private fun ovpn(host: String = "203.0.113.5", extra: String = "") =
        "client\ndev tun\nproto tcp\nremote $host 443\ncipher AES-128-CBC\n$extra\n$ca\n"

    private fun accepted(text: String): OpenVpnConfig =
        (OpenVpnConfigSanitizer.sanitize(text) as OpenVpnSanitizeResult.Accepted).config

    private fun rejection(text: String): OpenVpnRejection =
        (OpenVpnConfigSanitizer.sanitize(text) as OpenVpnSanitizeResult.Rejected).reason

    private fun csv(vararg rows: String) = (
        listOf(
            "*vpn_servers",
            "#HostName,IP,Score,Ping,Speed,CountryLong,CountryShort,NumVpnSessions,Uptime," +
                "TotalUsers,TotalTraffic,LogType,Operator,Message,OpenVPN_ConfigData_Base64",
        ) + rows + "*"
        ).joinToString("\r\n")

    private fun row(host: String, score: Int, message: String = "", config: String = ovpn(host)) =
        "h,$host,$score,9,100,Japan,JP,1,1,1,1,2weeks,op,$message," +
            Base64.getEncoder().encodeToString(config.toByteArray())

    @Test
    fun blockedOrFakeRouteFallsBackToTheNext() {
        val failed = mutableListOf<String>()
        val decision = refreshOpenVpnByRoutes(
            routes = listOf("refused", "block page", "good", "unused"),
            onFailure = { route, _ -> failed += route },
        ) { route ->
            when (route) {
                "refused" -> throw IOException()
                "block page" -> "<html>blocked</html>"
                "good" -> csv(row("203.0.113.5", 1))
                else -> error("must not be tried")
            }
        }
        assertEquals(1, (decision as OpenVpnRefreshDecision.Replace).servers.size)
        assertEquals(listOf("refused", "block page"), failed)
    }

    @Test
    fun starterListOfTestBuildsIsUsable() {
        val list = File("src/testServers/assets/openvpn_vpngate.csv")
        assumeTrue(list.exists(), "source packages carry no servers")
        val feed = OpenVpnFeedParser.parse(list.readText())
        assertTrue(feed.servers.size > 50)
        assertEquals(0, feed.rejected)
    }

    @Test
    fun listIsOverdueAfterADayOrAClockChange() {
        val day = 24 * 60 * 60_000L
        assertTrue(isOpenVpnListOverdue(0L, 10 * day))
        assertFalse(isOpenVpnListOverdue(10 * day, 10 * day + day / 2))
        assertTrue(isOpenVpnListOverdue(10 * day, 11 * day))
        assertTrue(isOpenVpnListOverdue(10 * day, 9 * day))
    }

    @Test
    fun noUsableRouteKeepsThePreviousList() {
        val decision = refreshOpenVpnByRoutes(listOf(1, 0)) { throw IOException() }
        assertEquals(OpenVpnRefreshDecision.KeepPrevious, decision)
    }

    @Test
    fun keepsEndpointAndServerCertificate() {
        val config = accepted(ovpn())
        assertEquals("203.0.113.5", config.host)
        assertEquals(443, config.port)
        assertEquals("tcp", config.protocol)
        assertTrue(config.text.contains("remote 203.0.113.5 443 tcp"))
        assertTrue(config.text.contains(ca))
    }

    @Test
    fun dropsScriptsPluginsAndRoutingOverrides() {
        val text = accepted(
            ovpn(extra = "script-security 2\nup /bin/sh\nplugin x.so\nmanagement 0.0.0.0 1\nroute-nopull")
        ).text
        listOf("script-security", "up /bin", "plugin", "management", "route-nopull").forEach {
            assertFalse(text.contains(it), it)
        }
        assertTrue(text.contains("redirect-gateway def1"))
    }

    @Test
    fun rejectsProfilesThatCannotWorkSafely() {
        assertEquals(OpenVpnRejection.NoRemote, rejection("client\n$ca"))
        assertEquals(OpenVpnRejection.NoServerAuthentication, rejection("client\nremote a.example 1194"))
        assertEquals(OpenVpnRejection.ExternalFile, rejection("remote a.example\nca ca.crt"))
        assertEquals(OpenVpnRejection.NeedsCredentials, rejection(ovpn(extra = "auth-user-pass")))
        assertEquals(OpenVpnRejection.UnsupportedMode, rejection("dev tap\nremote a.example\n$ca"))
        assertEquals(OpenVpnRejection.Malformed, rejection("remote a.example 99999\n$ca"))
        assertEquals(OpenVpnRejection.Malformed, rejection("remote a.example\n<ca>\nCERT"))
    }

    @Test
    fun readsInlineCredentialsWithoutWritingThemIntoTheProfile() {
        val config = accepted(ovpn(extra = "auth-user-pass\n<auth-user-pass>\nalice\ns3cret\n</auth-user-pass>"))
        assertEquals("alice", config.username)
        assertEquals("s3cret", config.password)
        assertFalse(config.text.contains("s3cret"))
    }

    @Test
    fun parsesVpnGateCsvOrderedByScoreAndDeduplicated() {
        val feed = OpenVpnFeedParser.parse(
            csv(
                row("203.0.113.1", 10),
                row("203.0.113.2", 50, message = "hello, world"),
                row("203.0.113.1", 20),
                "h,broken",
            )
        )
        assertEquals(listOf("203.0.113.2", "203.0.113.1"), feed.servers.map { it.config.host })
        assertEquals(1, feed.rejected)
        assertEquals("JP", feed.servers.first().countryCode)
        assertEquals("Japan", feed.servers.first().name)
    }

    @Test
    fun acceptsPlainAndBase64ProfilesWithTheSameStableId() {
        val plain = OpenVpnFeedParser.parse(ovpn()).servers.single()
        val encoded = OpenVpnFeedParser.parse(
            Base64.getEncoder().encodeToString(ovpn().toByteArray())
        ).servers.single()
        assertEquals(plain.id, encoded.id)
        assertFalse(plain.name.contains("203.0.113.5"))
    }

    @Test
    fun failedOrUnusableDownloadsKeepThePreviousList() {
        listOf(null, "", "<html>blocked</html>", csv()).forEach {
            assertEquals(OpenVpnRefreshDecision.KeepPrevious, decideOpenVpnRefresh(it))
        }
        assertTrue(decideOpenVpnRefresh(ovpn()) is OpenVpnRefreshDecision.Replace)
    }

    @Test
    fun aCompleteListReplacesThePreviousOneEvenWhenEveryDonorWithdrew() {
        val header = "#Score,CountryLong,CountryShort,OpenVPN_ConfigData_Base64"
        val config = Base64.getEncoder().encodeToString(ovpn().toByteArray())
        assertEquals(OpenVpnRefreshDecision.Replace(emptyList()), decideOpenVpnRefresh("$header\n*end\n"))
        assertEquals(OpenVpnRefreshDecision.KeepPrevious, decideOpenVpnRefresh("$header\n"))
        assertEquals(OpenVpnRefreshDecision.KeepPrevious, decideOpenVpnRefresh("$header\n1,Japan,JP,broken\n*end"))

        val server = OpenVpnFeedParser.parse("$header\n7,Japan 7,JP,$config\n*end\n").servers.single()
        assertEquals("Japan 7", server.name)
        assertEquals("JP", server.countryCode)
    }
}
