package com.v2ray.ang.ui.hardvpn

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.delay

/** Share of the stage taken by the tappable disc; the rest is the ring and its gap. */
private const val DISC_FRACTION = 164f / 216f
private const val CONNECTING_SWEEP = 100f
private const val GLOW_RADIUS_FRACTION = 0.65f
private val DiscRim = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.30f),
    0.35f to Color.White.copy(alpha = 0.12f),
)
private val FocusedRim = SolidColor(Color.White.copy(alpha = 0.9f))

/** Colours of one connect control. Connected is always green, whatever the engine. */
@Immutable
class ConnectPalette(
    val ringStart: Color,
    val ringEnd: Color,
    val headline: Color,
    val disc: Brush,
    val connectedDisc: Brush,
    val headlineSize: TextUnit = 22.sp,
    val detailSize: TextUnit = 14.sp,
)

val HomeConnectPalette = ConnectPalette(
    ringStart = Color(0xFF1246FF),
    ringEnd = BrandCyan,
    headline = Color.White,
    disc = Brush.linearGradient(listOf(Color(0xFF1B63FF), Color(0xFF0B38D8), Color(0xFF0828A6))),
    connectedDisc = Brush.linearGradient(listOf(Color(0xFF0F3B4A), Color(0xFF0A2438))),
)

private val ConnectedRingColors = listOf(Color(0xFF12B985), Color(0xFF5BF5C4))

@Composable
fun connectionStatusText(phase: ConnectionPhase): String = stringResource(
    when (phase) {
        ConnectionPhase.Disconnected -> R.string.hv_status_disconnected
        ConnectionPhase.Connecting -> R.string.hv_status_connecting
        ConnectionPhase.Connected -> R.string.hv_status_connected
        ConnectionPhase.Disconnecting -> R.string.hv_status_disconnecting
        ConnectionPhase.Error -> R.string.hv_status_error
    }
)

/** Headline above a connect control: the engine state, then the timer, a hint or the reason. */
@Composable
fun ConnectionStatus(
    phase: ConnectionPhase,
    sessionStartedAt: Long,
    message: String?,
    idleHint: String,
    palette: ConnectPalette,
    modifier: Modifier = Modifier,
) {
    val headlineColor by animateColorAsState(
        targetValue = when (phase) {
            ConnectionPhase.Connected -> HardGreen
            ConnectionPhase.Error -> Danger
            else -> palette.headline
        },
        animationSpec = tween(220),
        label = "statusColor",
    )
    Column(
        modifier = modifier.heightIn(min = 66.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = connectionStatusText(phase),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = headlineColor,
            fontSize = palette.headlineSize,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        if (phase == ConnectionPhase.Connected) {
            SessionTimer(sessionStartedAt = sessionStartedAt)
        }
        val detail = message ?: when (phase) {
            ConnectionPhase.Disconnected -> idleHint
            ConnectionPhase.Connecting -> stringResource(R.string.hv_hint_cancel)
            ConnectionPhase.Error -> stringResource(R.string.hv_hint_retry)
            ConnectionPhase.Connected, ConnectionPhase.Disconnecting -> null
        }
        if (detail != null) {
            Text(
                text = detail,
                color = when {
                    message == null -> Muted
                    phase == ConnectionPhase.Error -> Danger
                    phase == ConnectionPhase.Connected -> Gold
                    else -> Muted
                },
                fontSize = palette.detailSize,
                lineHeight = 21.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Real session timer. It only runs while the daemon reports a live tunnel and a start time
 * is known; a session that predates this UI shows "--:--:--" instead of a made-up duration.
 */
@Composable
fun SessionTimer(sessionStartedAt: Long) {
    var elapsedSeconds by remember(sessionStartedAt) { mutableLongStateOf(-1L) }

    LaunchedEffect(sessionStartedAt) {
        if (sessionStartedAt <= 0L) {
            elapsedSeconds = -1L
            return@LaunchedEffect
        }
        while (true) {
            val elapsed = (System.currentTimeMillis() - sessionStartedAt).coerceAtLeast(0L)
            elapsedSeconds = elapsed / 1000L
            // Align to the next second boundary; one lightweight wake per second at most.
            delay(1_000L - (elapsed % 1_000L))
        }
    }

    val text = if (elapsedSeconds < 0L) "--:--:--" else formatDuration(elapsedSeconds)
    val spoken = stringResource(R.string.hv_session_time, text)
    NumberText(
        text = text,
        color = Color.White,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { contentDescription = spoken },
    )
}

/**
 * Circular connect control shared by every engine. It only mirrors [phase]: tapping while
 * connecting cancels the real attempt and taps are ignored while disconnecting.
 *
 * Built for weak devices: gradients are allocated once, no blur or shader effect is used, and
 * state changes only touch the draw and layer phases. Nothing animates while idle.
 */
@Composable
fun ConnectButton(
    phase: ConnectionPhase,
    palette: ConnectPalette,
    stageSize: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    animate: Boolean = true,
    glyph: @Composable () -> Unit,
) {
    val connected = animateFloatAsState(
        targetValue = if (phase == ConnectionPhase.Connected) 1f else 0f,
        animationSpec = tween(POWER_COLOR_MS, easing = FastOutSlowInEasing),
        label = "connected",
    )
    val connecting = animateFloatAsState(
        targetValue = if (phase == ConnectionPhase.Connecting) 1f else 0f,
        animationSpec = tween(POWER_COLOR_MS / 2, easing = FastOutSlowInEasing),
        label = "connecting",
    )
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "pressScale",
    )
    val glowRadius = with(LocalDensity.current) { stageSize.toPx() * GLOW_RADIUS_FRACTION }
    val idleGlow = remember(palette, glowRadius) { glowBrush(palette.ringStart, glowRadius) }
    val connectedGlow = remember(glowRadius) { glowBrush(HardGreen, glowRadius) }
    val idleRing = remember(palette) {
        Brush.linearGradient(listOf(palette.ringStart, palette.ringEnd))
    }
    val connectedRing = remember { Brush.linearGradient(ConnectedRingColors) }

    val statusText = connectionStatusText(phase)
    val actionText = stringResource(
        when (phase) {
            ConnectionPhase.Connected, ConnectionPhase.Disconnecting -> R.string.hv_action_disconnect
            ConnectionPhase.Connecting -> R.string.hv_action_cancel
            ConnectionPhase.Disconnected, ConnectionPhase.Error -> R.string.hv_action_connect
        }
    )

    Box(modifier = modifier.size(stageSize), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val on = connected.value
            val busy = connecting.value
            // The glow is centred on the canvas and drawn past its bounds on purpose.
            drawCircle(brush = idleGlow, radius = glowRadius, alpha = 1f - on)
            if (on > 0f) drawCircle(brush = connectedGlow, radius = glowRadius, alpha = on)

            val stroke = Stroke(width = size.minDimension * 0.023f)
            val radius = size.minDimension / 2f - stroke.width * 1.5f
            drawCircle(color = Hairline, radius = radius, style = stroke)
            drawCircle(
                brush = idleRing,
                radius = radius,
                alpha = 0.55f * (1f - on) * (1f - busy),
                style = stroke,
            )
            if (on > 0f) drawCircle(connectedRing, radius, alpha = on, style = stroke)
        }

        if (phase == ConnectionPhase.Connecting) {
            ConnectingArc(
                brush = idleRing,
                rotating = animate,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = connecting.value },
            )
        }

        Box(
            modifier = Modifier
                .size(stageSize * DISC_FRACTION)
                .graphicsLayer {
                    scaleX = pressScale.value
                    scaleY = pressScale.value
                }
                .clip(CircleShape)
                .drawWithContent {
                    val on = connected.value
                    drawRect(palette.disc)
                    if (on > 0f) drawRect(palette.connectedDisc, alpha = on)
                    drawContent()
                    // The same light falls on the disc and its symbol, not only around the ring.
                    drawRect(idleGlow, alpha = 1f - on)
                    if (on > 0f) drawRect(connectedGlow, alpha = on)
                }
                .border(
                    width = if (focused) 3.dp else 1.dp,
                    brush = if (focused) FocusedRim else DiscRim,
                    shape = CircleShape,
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled && phase != ConnectionPhase.Disconnecting,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics {
                    contentDescription = actionText
                    stateDescription = statusText
                },
            contentAlignment = Alignment.Center,
        ) {
            glyph()
        }
    }
}

/** The radius must be explicit: by default the light would end at the ring and stay hidden. */
private fun glowBrush(color: Color, radius: Float): Brush = Brush.radialGradient(
    0f to color.copy(alpha = 0.27f),
    0.78f to color.copy(alpha = 0.08f),
    1f to color.copy(alpha = 0f),
    radius = radius,
)

/** Rotating the layer keeps the arc's drawing cached, so a frame costs one transform. */
@Composable
private fun ConnectingArc(brush: Brush, rotating: Boolean, modifier: Modifier = Modifier) {
    val rotation = remember { Animatable(-70f) }
    LaunchedEffect(rotating) {
        while (rotating) {
            rotation.animateTo(
                targetValue = rotation.value + 360f,
                animationSpec = tween(RING_ROTATION_MS, easing = LinearEasing),
            )
            rotation.snapTo(rotation.value % 360f)
        }
    }
    Canvas(modifier = modifier.graphicsLayer { rotationZ = rotation.value }) {
        val width = size.minDimension * 0.023f
        val inset = width * 1.5f
        drawArc(
            brush = brush,
            startAngle = 0f,
            sweepAngle = CONNECTING_SWEEP,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2f, size.height - inset * 2f),
            style = Stroke(width = width, cap = StrokeCap.Round),
        )
    }
}

/** Connection bar pinned under the server lists, so the action stays in reach while scrolling. */
@Composable
fun ConnectBar(
    serverName: String?,
    countryCode: String?,
    phase: ConnectionPhase,
    isActive: Boolean,
    onToggle: () -> Unit,
) {
    val status = if (isActive) phase else ConnectionPhase.Disconnected
    ConnectBarLayout(
        serverName = serverName,
        countryCode = countryCode,
        caption = if (serverName != null && status == ConnectionPhase.Disconnected) {
            stringResource(R.string.hv_selected)
        } else connectionStatusText(status),
        connected = isActive && phase == ConnectionPhase.Connected,
    ) {
        PrimaryButton(
            text = stringResource(
                when {
                    phase == ConnectionPhase.Connecting -> R.string.hv_action_cancel
                    phase == ConnectionPhase.Connected && isActive -> R.string.hv_action_disconnect
                    phase == ConnectionPhase.Connected -> R.string.hv_action_switch
                    else -> R.string.hv_action_connect
                }
            ),
            onClick = onToggle,
            sidePadding = 24.dp,
            enabled = phase != ConnectionPhase.Disconnecting,
            outlined = phase == ConnectionPhase.Connecting ||
                    (phase == ConnectionPhase.Connected && isActive),
        )
    }
}
