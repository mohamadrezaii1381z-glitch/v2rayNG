package com.v2ray.ang.ui.hardvpn

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.delay

/** Pixel size of the horizon artwork, and where the planet's edge peaks inside it. */
private const val HORIZON_RATIO = 998f / 244f
private const val HORIZON_APEX = 57f / 244f
private const val HORIZON_OVERSCAN = 1.22f
private val WIDE_PAGE = 600.dp

/**
 * Home screen: one decision (connect), the server it will use, and the live speed. Every
 * dynamic value comes from [HardVpnUiState], which is fed by the real engine.
 */
@Composable
fun HomeScreen(
    state: HardVpnUiState,
    isResumed: Boolean,
    onToggleConnection: () -> Unit,
    onPremiumClick: () -> Unit,
    onServerCardClick: () -> Unit,
    onRecentClick: (HomeServer) -> Unit,
    onSponsorsClick: () -> Unit,
    onAboutClick: () -> Unit,
    onSampleTraffic: () -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
    onRefreshHome: () -> Unit,
) {
    LaunchedEffect(state.phase, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (state.phase == ConnectionPhase.Connected) {
            onSampleTraffic()
            delay(TRAFFIC_SAMPLE_INTERVAL_MS)
        }
    }

    HardVpnPage(
        bottomBar = {
            HardVpnBottomNavigation(
                selected = state.destination,
                compact = false,
                onSelect = onDestination,
            )
        },
    ) {
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val pageWidth = maxWidth
            val pageHeight = maxHeight
            val narrow = pageWidth < 360.dp
            // On phones the status follows the header; only taller pages push it down.
            val topGap = ((pageHeight - 780.dp) / 2).coerceAtLeast(if (pageHeight < 700.dp) 4.dp else 8.dp)
            // Header, status, cards and gaps need about 515dp; the control takes what is left.
            val stageSize = minOf(pageHeight - 515.dp, pageWidth - 64.dp).coerceIn(148.dp, 216.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = pageHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HomeHeader(
                        narrow = narrow,
                        refreshing = state.refreshing,
                        onPremiumClick = onPremiumClick,
                        onRefresh = onRefreshHome,
                    )
                    Spacer(Modifier.height(topGap))
                    ConnectionStatus(
                        phase = state.phase,
                        sessionStartedAt = state.sessionStartedAt,
                        message = state.statusMessage,
                        idleHint = stringResource(R.string.hv_hint_connect),
                        palette = HomeConnectPalette,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    ConnectOnHorizon(
                        phase = state.phase,
                        stageSize = stageSize,
                        pageWidth = pageWidth,
                        animate = isResumed,
                        onClick = onToggleConnection,
                    )
                }

                Column(
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                ) {
                    ServerCard(state = state, pageWidth = pageWidth, onClick = onServerCardClick)
                    RecentServers(state = state, onSelect = onRecentClick)
                    FlowRow(modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        FooterLink(AppIcon.Heart, Gold, stringResource(R.string.hv_sponsors), onSponsorsClick)
                        FooterLink(AppIcon.Info, LightBlue, stringResource(R.string.title_about), onAboutClick)
                    }
                }
            }
        }
    }
}

/** The connect control rising over the logo's Earth, which lights up fully once connected. */
@Composable
private fun ConnectOnHorizon(
    phase: ConnectionPhase,
    stageSize: Dp,
    pageWidth: Dp,
    animate: Boolean,
    onClick: () -> Unit,
) {
    // The page column is narrower than a wide window, so its Earth has to fade out at the sides.
    val fadeSides = pageWidth >= WIDE_PAGE
    val horizonWidth = if (fadeSides) pageWidth else pageWidth * HORIZON_OVERSCAN
    val horizonHeight = horizonWidth / HORIZON_RATIO
    val horizonTop = stageSize - 8.dp - horizonHeight * HORIZON_APEX
    val light = animateFloatAsState(
        targetValue = if (phase == ConnectionPhase.Connected) 1f else 0.62f,
        animationSpec = tween(POWER_COLOR_MS),
        label = "horizonLight",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(stageSize + 58.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Image(
            painter = painterResource(R.drawable.hardvpn_horizon),
            contentDescription = null,
            modifier = Modifier
                .offset(y = horizonTop)
                .requiredWidth(horizonWidth)
                .aspectRatio(HORIZON_RATIO)
                .graphicsLayer { alpha = light.value }
                .then(if (fadeSides) Modifier.fadeSidesInto(Navy) else Modifier),
            contentScale = ContentScale.FillBounds,
        )
        ConnectButton(
            phase = phase,
            palette = HomeConnectPalette,
            stageSize = stageSize,
            onClick = onClick,
            animate = animate,
        ) {
            DrawIcon(AppIcon.Power, Color.White, Modifier.size(stageSize * 0.29f))
        }
    }
}

private fun Modifier.fadeSidesInto(color: Color): Modifier = drawWithCache {
    val brush = Brush.horizontalGradient(
        0f to color,
        0.22f to color.copy(alpha = 0f),
        0.78f to color.copy(alpha = 0f),
        1f to color,
    )
    onDrawWithContent {
        drawContent()
        drawRect(brush)
    }
}

@Composable
private fun HomeHeader(
    narrow: Boolean,
    refreshing: Boolean,
    onPremiumClick: () -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 18.dp)
            .heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.hardvpn_mark),
            contentDescription = null,
            modifier = Modifier.size(width = 48.dp, height = 38.dp),
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 9.dp)) {
            Text(
                text = buildAnnotatedString {
                    append("Hard")
                    withStyle(SpanStyle(color = BrandCyan)) { append("VPN") }
                },
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HeaderIconButton(
            icon = AppIcon.Refresh,
            label = stringResource(R.string.hv_action_refresh),
            enabled = !refreshing,
            onClick = onRefresh,
        )
        val premium = stringResource(R.string.hv_premium)
        if (narrow) {
            HeaderIconButton(
                icon = AppIcon.Crown,
                label = premium,
                onClick = onPremiumClick,
                tint = Gold,
                container = Gold.copy(alpha = 0.10f),
            )
        } else {
            Row(
                modifier = Modifier
                    .padding(start = 8.dp, end = 2.dp)
                    .height(48.dp)
                    .padding(vertical = 2.dp)
                    .clip(ControlShape)
                    .background(Gold.copy(alpha = 0.10f))
                    .clickable(role = Role.Button, onClick = onPremiumClick)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                DrawIcon(AppIcon.Crown, Gold, Modifier.size(18.dp))
                Text(
                    text = premium,
                    color = Gold,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The server in use or used next, with the live speed below it while connected. The whole card
 * is one action that opens the server list; the pill only makes that visible.
 */
@Composable
private fun ServerCard(state: HardVpnUiState, pageWidth: Dp, onClick: () -> Unit) {
    val server = currentHomeServer(state)
    val country = countryName(server?.countryCode)
    val subtitle = when (server?.kind) {
        null -> null
        RecentKind.WireGuard, RecentKind.OpenVpn, RecentKind.Explore -> stringResource(server.kind.label)
        RecentKind.Home -> when {
            // The smallest phones only have room for the ping.
            pageWidth < 340.dp && server.pingMs != null -> null
            state.autoSelect -> stringResource(if (pageWidth < 380.dp) R.string.hv_server_fastest_short else R.string.hv_server_fastest)
            country != null -> server.name
            else -> null
        }
    }
    HardVpnCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onClick)
                    .heightIn(min = 72.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ServerSymbol(server, size = 46.dp)
                Column(modifier = Modifier.weight(1f).padding(horizontal = 13.dp)) {
                    Text(
                        text = country ?: server?.name?.ifBlank { null }
                            ?: stringResource(if (state.autoSelect) R.string.hv_server_fastest else R.string.hv_server_none),
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                modifier = Modifier.weight(1f, fill = false),
                                color = Muted,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (server?.pingMs != null) PingBadge(pingMs = server.pingMs, gap = 6.dp, fontSize = 12.sp)
                    }
                }
                Text(
                    text = stringResource(if (server == null) R.string.hv_picker_title else R.string.hv_server_change),
                    modifier = Modifier
                        .background(Color(0xFF14306F), RoundedCornerShape(13.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    color = Color(0xFFCFE3FF),
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            // WireGuard traffic is deliberately not shown.
            if (state.isConnected && state.wireGuard.activeProfileId == null) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
                Row(modifier = Modifier.height(46.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiveSpeed(AppIcon.Download, R.string.hv_download, DownloadAccent, state.downloadSpeed, Modifier.weight(1f))
                    Box(Modifier.size(width = 1.dp, height = 26.dp).background(Hairline))
                    LiveSpeed(AppIcon.Upload, R.string.hv_upload, UploadAccent, state.uploadSpeed, Modifier.weight(1f))
                }
            }
        }
    }
}

/** Live speed from the engine's own counters. */
@Composable
private fun LiveSpeed(
    icon: AppIcon,
    @StringRes label: Int,
    accent: Color,
    bytesPerSecond: Long,
    modifier: Modifier,
) {
    Row(
        modifier = modifier.padding(horizontal = 6.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        DrawIcon(icon, accent, Modifier.size(17.dp), strokeWidth = 2.2f)
        Text(
            text = stringResource(label),
            modifier = Modifier.weight(1f, fill = false),
            color = Muted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        NumberText(formatSpeed(bytesPerSecond), Color.White, 14.sp, fontWeight = FontWeight.Bold)
    }
}

/** Up to three servers that connected before, each one tap away. */
@Composable
private fun RecentServers(state: HardVpnUiState, onSelect: (HomeServer) -> Unit) {
    val recents = remember(
        state.recents, state.home, state.explore, state.wireGuard, state.openVpn,
        state.selectedHome, state.selectedExplore, state.activeDomain, state.phase,
    ) { visibleRecents(state) }
    SectionLabel(
        text = stringResource(R.string.hv_recents),
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 8.dp),
    )
    if (recents.isEmpty()) {
        Text(
            text = stringResource(R.string.hv_recents_empty),
            modifier = Modifier
                .fillMaxWidth()
                .background(CardColor, RoundedCornerShape(18.dp))
                .padding(horizontal = 16.dp, vertical = 18.dp),
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 21.sp,
            textAlign = TextAlign.Center,
        )
        return
    }
    val countries = recents.map { countryName(it.countryCode) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        recents.forEachIndexed { index, server ->
            // Two servers of one country are told apart by their own names.
            val country = countries[index]?.takeIf { name -> countries.count { it == name } == 1 }
            key(server.kind, server.id) {
                RecentTile(
                    server = server,
                    title = country ?: server.name,
                    enabled = !state.isBusy,
                    onClick = { onSelect(server) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // Keeps the tiles the same size while there are fewer than three.
        repeat(MAX_SHOWN_RECENTS - recents.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun RecentTile(
    server: HomeServer,
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val action = stringResource(R.string.hv_action_connect)
    val shape = remember { RoundedCornerShape(18.dp) }
    Column(
        modifier = modifier
            .clip(shape)
            .background(CardColor)
            .border(1.dp, Hairline, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = action, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ServerSymbol(server, size = 34.dp)
        Text(
            text = title,
            modifier = Modifier.padding(top = 3.dp),
            color = Color.White,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(Modifier.heightIn(min = 23.dp), contentAlignment = Alignment.Center) {
            when (server.kind) {
                RecentKind.Home, RecentKind.Explore -> PingBadge(server.pingMs, gap = 5.dp, fontSize = 11.sp)
                RecentKind.WireGuard, RecentKind.OpenVpn -> Text(
                    text = stringResource(server.kind.label),
                    color = if (server.kind == RecentKind.WireGuard) Color(0xFFD7A6FF) else LightBlue,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Flag of the server, or the WireGuard shield, whose profiles have no known country. */
@Composable
private fun ServerSymbol(server: HomeServer?, size: Dp) {
    if (server?.kind != RecentKind.WireGuard) {
        CountryFlagChip(countryCode = server?.countryCode, size = size)
        return
    }
    Box(
        modifier = Modifier.size(size).background(Color(0xFF2C1657), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        DrawIcon(AppIcon.Shield, Color(0xFFD7A6FF), Modifier.size(size * 0.52f))
    }
}

private val RecentKind.label: Int
    @StringRes get() = when (this) {
        RecentKind.Home -> R.string.hv_nav_home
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
        DrawIcon(icon, tint, Modifier.size(17.dp))
        Text(
            text = label,
            color = Color(0xFFB9C6E0),
            fontSize = 13.sp,
            maxLines = 1,
        )
    }
}
