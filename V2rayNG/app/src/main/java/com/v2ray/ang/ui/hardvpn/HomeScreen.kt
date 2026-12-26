package com.v2ray.ang.ui.hardvpn

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.delay

/** The same for a flag and an emblem, so another server never moves the page. */
private val MarkerDiameter = 116.dp

/**
 * Home screen: one decision (connect), the server it will use and where that server is. Every
 * dynamic value comes from [HardVpnUiState], which is fed by the real engine.
 */
@Composable
fun HomeScreen(
    state: HardVpnUiState,
    isResumed: Boolean,
    onToggleConnection: () -> Unit,
    onAutomaticConnect: () -> Unit,
    onPremiumClick: () -> Unit,
    onServerCardClick: () -> Unit,
    onRecentClick: (HomeServer) -> Unit,
    onSponsorsClick: () -> Unit,
    onAboutClick: () -> Unit,
    onSampleTraffic: () -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
) {
    LaunchedEffect(state.phase, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (state.phase == ConnectionPhase.Connected) {
            onSampleTraffic()
            delay(TRAFFIC_SAMPLE_INTERVAL_MS)
        }
    }

    val automatic = state.showsAutomatic
    val server = if (automatic) null else currentHomeServer(state)
    // Without any history the main button searches the best server; during a search it cancels.
    val onMainAction = if (automatic && !state.isBusy) onAutomaticConnect else onToggleConnection
    val country = countryName(server?.countryCode)
    // The map marks a place only when the server's country is really known.
    val code = server?.countryCode?.takeIf { country != null }
    // WireGuard traffic is deliberately not shown.
    val showSpeed = state.isConnected && state.wireGuard.activeProfileId == null
    MapPage(
        theme = HomeMapTheme,
        countryCode = code,
        connected = state.isConnected,
        destination = state.destination,
        onDestination = onDestination,
        header = { BrandHeader(BrandCyan) { PremiumPill(onPremiumClick) } },
        markerDiameter = MarkerDiameter,
        marker = { diameter ->
            when {
                automatic -> AutoMarker(state.phase, isResumed, diameter, onMainAction)
                code != null -> FlagMarker(code, state.phase, isResumed, diameter, onMainAction)
                else -> EmblemMarker(server?.kind == RecentKind.WireGuard, state.phase, isResumed, diameter, onMainAction)
            }
        },
        captionHeight = 86.dp,
        caption = {
            val name = if (automatic) stringResource(R.string.hv_auto_server) else country ?: server?.name?.ifBlank { null }
            Spacer(Modifier.height(12.dp))
            if (name != null) MarkerLabel(name, HomeMapTheme)
            if (showSpeed) {
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    LiveSpeed(AppIcon.Download, R.string.hv_download, DownloadAccent, state.downloadSpeed)
                    LiveSpeed(AppIcon.Upload, R.string.hv_upload, UploadAccent, state.uploadSpeed)
                }
            }
        },
    ) {
        ConnectionStatus(state.phase, state.sessionStartedAt, state.statusMessage)
        Spacer(Modifier.height(8.dp))
        ServerCard(server, country, automatic, state.automatic, homeFallback(state) != null, onServerCardClick)
        Spacer(Modifier.height(12.dp))
        ConnectAction(phase = state.phase, onClick = onMainAction)
        QuickConnect(state = state, onAutomatic = onAutomaticConnect, onSelect = onRecentClick)
        FlowRow(horizontalArrangement = Arrangement.Center) {
            FooterLink(AppIcon.Heart, Gold, stringResource(R.string.hv_sponsors), onSponsorsClick)
            FooterLink(AppIcon.Info, LightBlue, stringResource(R.string.title_about), onAboutClick)
        }
    }
}

@Composable
private fun PremiumPill(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .height(48.dp)
            .padding(vertical = 3.dp)
            .clip(CircleShape)
            .background(Gold)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        DrawIcon(AppIcon.Crown, Color(0xFF3A2A05), Modifier.size(18.dp), strokeWidth = 2f)
        Text(
            text = stringResource(R.string.hv_premium),
            color = Color(0xFF3A2A05),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * The server in use or used next. The whole card is one action that opens the server list.
 * [searches] stands for the automatic server before it is found, [automatic] for a connection
 * that it made.
 */
@Composable
private fun ServerCard(
    server: HomeServer?,
    country: String?,
    searches: Boolean,
    automatic: Boolean,
    hasServers: Boolean,
    onClick: () -> Unit,
) {
    val title = if (server != null && country != null) numberedTitle(server, country)
    else server?.name?.ifBlank { null } ?: stringResource(
        when {
            searches -> R.string.hv_auto_server
            hasServers -> R.string.hv_server_fastest
            else -> R.string.hv_server_none
        }
    )
    // The narrowest phones need the room for the server's label.
    val narrow = LocalConfiguration.current.screenWidthDp < 350
    val subtitle = when {
        server == null -> if (searches) stringResource(R.string.hv_auto_server_detail) else null
        else -> stringResource(server.label)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(SheetCard)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.hv_picker_title),
                onClick = onClick,
            )
            .heightIn(min = 70.dp)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searches) AutoBadge(44.dp) else ServerSymbol(server, size = 44.dp)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 13.dp)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 17.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Always one line, even without a label or ping, so every server gives the same card.
            Row(
                modifier = Modifier.height(with(LocalDensity.current) { 20.sp.toDp() }),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (subtitle != null) {
                    // The lightning marks a server that the automatic choice found.
                    val found = automatic && server != null
                    val spoken = if (found) stringResource(R.string.hv_auto_from, subtitle) else subtitle
                    if (found) AutoBolt(15.dp)
                    Text(
                        text = subtitle,
                        modifier = Modifier.weight(1f, fill = false).semantics { contentDescription = spoken },
                        color = Muted,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (server?.pingMs != null) {
                    PingBadge(
                        pingMs = server.pingMs,
                        gap = 6.dp,
                        fontSize = 13.sp,
                        showBars = !narrow,
                    )
                }
            }
        }
        if (!narrow || server == null) {
            Text(
                text = stringResource(if (server == null && !searches) R.string.hv_picker_title else R.string.hv_server_change),
                color = HomeMapTheme.action,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        DrawIcon(
            icon = AppIcon.Chevron,
            color = HomeMapTheme.action,
            modifier = Modifier.padding(start = 4.dp).size(18.dp),
            strokeWidth = 2.2f,
        )
    }
}

/** Live speed from the engine's own counters. */
@Composable
private fun LiveSpeed(icon: AppIcon, @StringRes label: Int, accent: Color, bytesPerSecond: Long) {
    val name = stringResource(label)
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = name },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        DrawIcon(icon, accent, Modifier.size(16.dp), strokeWidth = 2.4f)
        NumberText(formatSpeed(bytesPerSecond), Color.White, 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

private val RecentSymbolSize = 46.dp
private val RecentTitleLine = 22.sp
private val RecentDetailLine = 23.sp

/** One tap each: the automatic server first, then the servers that connected before. */
@Composable
private fun ColumnScope.QuickConnect(
    state: HardVpnUiState,
    onAutomatic: () -> Unit,
    onSelect: (HomeServer) -> Unit,
) {
    val recents = remember(
        state.recents, state.home, state.explore, state.wireGuard, state.openVpn,
        state.selectedHome, state.selectedExplore, state.activeDomain, state.phase,
        state.connectTarget, state.homeChosen, state.autoSelect, state.showsAutomatic,
    ) { visibleRecents(state) }
    SectionLabel(
        text = stringResource(R.string.hv_quick_connect),
        modifier = Modifier.align(Alignment.Start).padding(top = 15.dp, bottom = 4.dp),
    )
    // As high as the tiles, so the first connection does not resize the page.
    val height = RecentSymbolSize + 14.dp + with(LocalDensity.current) { RecentTitleLine.toDp() + RecentDetailLine.toDp() }
    val titles = recentTitles(recents, recents.map { countryName(it.countryCode) })
    Row(Modifier.height(height)) {
        QuickTile(
            title = stringResource(R.string.hv_auto_short),
            onClick = onAutomatic,
            modifier = Modifier.weight(1f),
            symbol = { AutoBadge(RecentSymbolSize) },
        ) {
            TileLabel(stringResource(R.string.hv_auto_short_detail))
        }
        if (recents.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(MAX_SHOWN_RECENTS.toFloat())
                    .fillMaxHeight()
                    .padding(start = 8.dp)
                    .background(SheetCard, CardShape)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.hv_recents_empty),
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            recents.forEachIndexed { index, server ->
                key(server.kind, server.id) {
                    // "WireGuard Server 2" is too wide for one line of a tile.
                    val wireGuard = server.kind == RecentKind.WireGuard
                    QuickTile(
                        title = if (wireGuard) server.name.substringBefore(' ') else titles[index],
                        onClick = { onSelect(server) },
                        modifier = Modifier.weight(1f),
                        symbol = { ServerSymbol(server, size = RecentSymbolSize) },
                    ) {
                        if (wireGuard) TileLabel(server.name.substringAfter(' ')) else RecentDetail(server)
                    }
                }
            }
            // Keeps the tiles the same size while there are fewer than the maximum.
            repeat(MAX_SHOWN_RECENTS - recents.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun QuickTile(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier,
    symbol: @Composable () -> Unit,
    detail: @Composable () -> Unit,
) {
    val action = stringResource(R.string.hv_action_connect)
    Column(
        modifier = modifier
            .clip(CardShape)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
            .padding(horizontal = 3.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        symbol()
        Text(
            text = title,
            modifier = Modifier.padding(top = 4.dp),
            color = Color.White,
            fontSize = 14.sp,
            lineHeight = RecentTitleLine,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            // Similar names often differ only at the end.
            overflow = TextOverflow.MiddleEllipsis,
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { detail() }
    }
}

@Composable
private fun TileLabel(text: String) {
    Text(
        text = text,
        color = Muted,
        fontSize = 12.sp,
        lineHeight = 19.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The last real ping, or the section of engines without one here. */
@Composable
private fun RecentDetail(server: HomeServer) {
    when (server.kind) {
        RecentKind.Home, RecentKind.Explore -> {
            val ping = server.pingMs?.takeIf { it > 0L }
            val spoken = if (ping == null) {
                stringResource(R.string.hv_ping_unknown)
            } else {
                stringResource(R.string.hv_ping_value, ping.toInt())
            }
            NumberText(
                text = pingLabel(ping),
                color = Muted,
                fontSize = 12.sp,
                modifier = Modifier.semantics { contentDescription = spoken },
                fontWeight = FontWeight.Normal,
            )
        }

        RecentKind.WireGuard, RecentKind.OpenVpn -> TileLabel(stringResource(server.label))
    }
}

/** Flag of the server, or the WireGuard dragon, whose profiles have no known country. */
@Composable
private fun ServerSymbol(server: HomeServer?, size: Dp) {
    if (server?.kind == RecentKind.WireGuard) {
        WireGuardBadge(size)
    } else {
        CountryFlagChip(countryCode = server?.countryCode, size = size)
    }
}

/** Where the server comes from. Only the publisher's own lists carry the HardVPN name. */
private val HomeServer.label: Int
    @StringRes get() = when (kind) {
        RecentKind.Home -> if (official) R.string.hv_official_server else R.string.hv_nav_home
        RecentKind.Explore -> R.string.hv_nav_explore
        RecentKind.WireGuard -> R.string.hv_nav_wireguard
        RecentKind.OpenVpn -> R.string.hv_nav_openvpn
    }

@Composable
private fun FooterLink(icon: AppIcon, tint: Color, label: String, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DrawIcon(icon, tint, Modifier.size(16.dp))
        Text(
            text = label,
            color = Muted,
            fontSize = 13.sp,
            maxLines = 1,
        )
    }
}
