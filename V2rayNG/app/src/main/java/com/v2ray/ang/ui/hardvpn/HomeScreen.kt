package com.v2ray.ang.ui.hardvpn

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
            val topGap = ((pageHeight - 780.dp) / 2).coerceAtLeast(if (pageHeight < 620.dp) 4.dp else 14.dp)
            // Header, status, cards and gaps need about 450dp; the control takes what is left.
            val stageSize = minOf(pageHeight - 450.dp, pageWidth - 64.dp).coerceIn(148.dp, 216.dp)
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
                    Spacer(Modifier.height(20.dp))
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
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SelectedServerCard(state = state, narrow = narrow, onClick = onServerCardClick)
                    TrafficCard(state = state)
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
            .height(stageSize + 76.dp),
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

/** The server the next connection uses. Name, country and measured ping only. */
@Composable
private fun SelectedServerCard(state: HardVpnUiState, narrow: Boolean, onClick: () -> Unit) {
    val hasServer = state.activeServerName.isNotBlank()
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = CardColor,
        border = CardBorder,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 72.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountryFlagChip(countryCode = state.activeServerCountryCode, size = 44.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 13.dp),
            ) {
                Text(
                    text = state.activeServerName.ifBlank { stringResource(R.string.hv_server_none) },
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        if (state.autoSelect && state.activeDomain == ConfigDomain.Home) {
                            if (narrow) R.string.hv_auto_title else R.string.hv_server_auto
                        } else {
                            R.string.hv_server_choose
                        }
                    ),
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasServer) PingBadge(pingMs = state.activeServerPing)
            DrawIcon(
                AppIcon.Chevron,
                Muted,
                Modifier
                    .padding(start = 8.dp)
                    .size(18.dp),
            )
        }
    }
}

/** Live speed from the engine's own counters; a dash while there is no tunnel. */
@Composable
private fun TrafficCard(state: HardVpnUiState) {
    HardVpnCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrafficValue(
                label = stringResource(R.string.hv_download),
                icon = AppIcon.Download,
                accent = DownloadAccent,
                value = if (state.isConnected) formatSpeed(state.downloadSpeed) else "—",
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(width = 1.dp, height = 38.dp).background(Hairline))
            TrafficValue(
                label = stringResource(R.string.hv_upload),
                icon = AppIcon.Upload,
                accent = UploadAccent,
                value = if (state.isConnected) formatSpeed(state.uploadSpeed) else "—",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TrafficValue(
    label: String,
    icon: AppIcon,
    accent: Color,
    value: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(accent.copy(alpha = 0.12f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            DrawIcon(icon, accent, Modifier.size(18.dp))
        }
        Column {
            Text(
                text = label,
                color = Muted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            NumberText(text = value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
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
