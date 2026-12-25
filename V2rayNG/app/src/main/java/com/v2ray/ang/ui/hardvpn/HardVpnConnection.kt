package com.v2ray.ang.ui.hardvpn

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.delay

private const val CONNECTING_SWEEP = 100f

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

/** Room for two lines, whatever is shown, so the controls below never move. */
private val DetailHeight = 40.sp

/**
 * State badge and headline, with one detail below: the timer, the engine's reason or a short hint.
 * The block has the same height in every state, so connecting never resizes the page.
 */
@Composable
fun ConnectionStatus(phase: ConnectionPhase, sessionStartedAt: Long, message: String?) {
    val connected = phase == ConnectionPhase.Connected
    val badge = when (phase) {
        ConnectionPhase.Connected -> Color(0xFF22DFA0)
        ConnectionPhase.Error -> Danger
        ConnectionPhase.Connecting, ConnectionPhase.Disconnecting -> LightBlue
        ConnectionPhase.Disconnected -> Color(0xFFFFB547)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(28.dp).background(badge, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                DrawIcon(
                    icon = if (connected) AppIcon.Check else AppIcon.Power,
                    color = Color(0xFF06281D),
                    modifier = Modifier.size(17.dp),
                    strokeWidth = 2.8f,
                )
            }
            Text(
                text = connectionStatusText(phase),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = Color.White,
                fontSize = 22.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier.height(with(LocalDensity.current) { DetailHeight.toDp() }),
            contentAlignment = Alignment.Center,
        ) {
            if (connected && message == null) {
                SessionTimer(sessionStartedAt = sessionStartedAt)
            } else {
                Text(
                    text = message ?: stringResource(
                        if (phase == ConnectionPhase.Connecting || phase == ConnectionPhase.Disconnecting) {
                            R.string.hv_hint_wait
                        } else {
                            R.string.hv_hint_tap
                        }
                    ),
                    color = when {
                        message == null -> Muted
                        phase == ConnectionPhase.Error -> Danger
                        else -> Gold
                    },
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Real session timer. It only runs while the daemon reports a live tunnel and a start time
 * is known; a session that predates this UI shows "--:--:--" instead of a made-up duration.
 */
@Composable
fun SessionTimer(sessionStartedAt: Long) {
    // Counted from the first frame on; the placeholder must not flash before the time.
    var elapsedSeconds by remember(sessionStartedAt) {
        mutableLongStateOf(
            if (sessionStartedAt <= 0L) -1L else (System.currentTimeMillis() - sessionStartedAt).coerceAtLeast(0L) / 1000L
        )
    }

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
        color = Color(0xFFC5D2EE),
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        // Its own layer, so the tick each second redraws the digits and not the page around them.
        modifier = Modifier.graphicsLayer().semantics { contentDescription = spoken },
    )
}

/** What a tap on a connect control does in [phase]. */
@Composable
internal fun connectActionText(phase: ConnectionPhase): String = stringResource(
    when (phase) {
        ConnectionPhase.Connected -> R.string.hv_action_disconnect
        ConnectionPhase.Connecting -> R.string.hv_action_cancel_connect
        ConnectionPhase.Disconnected, ConnectionPhase.Disconnecting, ConnectionPhase.Error ->
            R.string.hv_action_connect
    }
)

private val ActionShape = RoundedCornerShape(22.dp)
private val ActionBrush = Brush.horizontalGradient(listOf(Color(0xFF0FA3FF), Color(0xFF1450FF)))
private val ActionRim = Brush.verticalGradient(listOf(Color(0x73FFFFFF), Color(0x14FFFFFF)))

/**
 * The large connect button of a map page. It only mirrors [phase]: tapping while connecting
 * cancels the real attempt. While disconnecting it already offers the next connect, which starts
 * as soon as the old tunnel is closed, so the button is never locked.
 */
@Composable
fun ConnectAction(
    phase: ConnectionPhase,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Brush = ActionBrush,
) {
    val idle = phase != ConnectionPhase.Connected && phase != ConnectionPhase.Connecting
    val status = connectionStatusText(phase)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = tween(120),
        label = "pressScale",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .clip(ActionShape)
            .then(if (idle) Modifier.background(fill) else Modifier.background(Color(0x12FFFFFF)))
            .then(
                when {
                    focused -> Modifier.border(3.dp, Color.White, ActionShape)
                    idle -> Modifier.border(1.dp, ActionRim, ActionShape)
                    else -> Modifier.border(1.5.dp, Color(0x38FFFFFF), ActionShape)
                }
            )
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { stateDescription = status }
            .heightIn(min = 66.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp, Alignment.CenterHorizontally),
    ) {
        DrawIcon(
            icon = if (phase == ConnectionPhase.Connecting) AppIcon.Close else AppIcon.Power,
            color = Color.White,
            modifier = Modifier.size(25.dp),
            strokeWidth = 2.4f,
        )
        Text(
            text = connectActionText(phase),
            color = Color.White,
            fontSize = 20.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * Rotating the layer keeps the arc's drawing cached, so a frame costs one transform. It stands
 * still while [rotating] is off and when the user has turned system animations off.
 */
@Composable
internal fun ConnectingArc(color: Color, rotating: Boolean, modifier: Modifier = Modifier) {
    val rotation = remember { Animatable(-70f) }
    LaunchedEffect(rotating) {
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        while (rotating) {
            rotation.animateTo(
                targetValue = rotation.value + 360f,
                animationSpec = tween(RING_ROTATION_MS, easing = LinearEasing),
            )
            rotation.snapTo(rotation.value % 360f)
        }
    }
    Canvas(modifier = modifier.graphicsLayer { rotationZ = rotation.value }) {
        val width = 4.dp.toPx()
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = CONNECTING_SWEEP,
            useCenter = false,
            topLeft = Offset(width / 2f, width / 2f),
            size = Size(size.width - width, size.height - width),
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
            // One width for all its labels, so the bar keeps its shape while connecting.
            modifier = Modifier.widthIn(min = 124.dp),
            sidePadding = 16.dp,
            outlined = phase == ConnectionPhase.Connecting ||
                    (phase == ConnectionPhase.Connected && isActive),
        )
    }
}
