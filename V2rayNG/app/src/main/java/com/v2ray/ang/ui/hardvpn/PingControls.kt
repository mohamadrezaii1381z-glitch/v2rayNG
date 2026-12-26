package com.v2ray.ang.ui.hardvpn

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Space a list keeps free at its end, so that [PingFab] never covers the last row. */
val PingFabClearance = 92.dp

private val FabShape = RoundedCornerShape(21.dp)

/**
 * Large lightning button that measures and sorts a server list. It sits at the bottom right in
 * both reading directions. [progress] is the share of servers that answered, null while idle.
 */
@Composable
fun BoxScope.PingFab(progress: Float?, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.hv_action_ping_sort)
    val running = stringResource(R.string.hv_ping_measuring)
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val shown = animateFloatAsState(progress ?: 0f, tween(400), label = "pingProgress")
    Box(
        modifier = Modifier
            .align(AbsoluteAlignment.BottomRight)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .size(64.dp)
            .shadow(8.dp, FabShape)
            .clip(FabShape)
            .background(PrimaryBrush)
            .then(if (focused) Modifier.border(3.dp, Color.White, FabShape) else Modifier)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White),
                enabled = enabled && progress == null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = label
                if (progress != null) stateDescription = running
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(46.dp)) {
            if (progress != null) {
                val width = 3.5.dp.toPx()
                val topLeft = Offset(width / 2f, width / 2f)
                val arc = Size(size.width - width, size.height - width)
                val style = Stroke(width, cap = StrokeCap.Round)
                drawArc(Color.White.copy(alpha = 0.28f), 0f, 360f, false, topLeft, arc, style = style)
                drawArc(Color.White, -90f, 360f * shown.value.coerceIn(0.03f, 1f), false, topLeft, arc, style = style)
            }
            val scale = size.width * (if (progress == null) 0.76f else 0.5f) / 24f
            drawBolt(SolidColor(Color.White), scale)
        }
    }
}

private val BoltFill = Brush.verticalGradient(listOf(Color(0xFFFFE27A), Color(0xFFFFA928)))

/** Lightning of the automatic server, in the middle of its parent. */
@Composable
fun AutoBolt(size: Dp) {
    Canvas(Modifier.size(size)) { drawBolt(BoltFill, this.size.minDimension / 24f) }
}

/** Filled lightning around the centre; [scale] is the size of one of its 24 grid units. */
private fun DrawScope.drawBolt(brush: Brush, scale: Float) {
    val left = center.x - 12f * scale
    val top = center.y - 12f * scale
    val bolt = Path().apply {
        BOLT.forEachIndexed { index, (x, y) ->
            if (index == 0) moveTo(left + x * scale, top + y * scale)
            else lineTo(left + x * scale, top + y * scale)
        }
        close()
    }
    drawPath(bolt, brush, style = Fill)
    drawPath(bolt, brush, style = Stroke(1.6f * scale, join = StrokeJoin.Round))
}

private val BOLT = listOf(13f to 2.5f, 4.5f to 13.5f, 11f to 13.5f, 10f to 21.5f, 19.5f to 9.8f, 12.6f to 9.8f)

/** Fastest measured server first; unmeasured ones keep their own order at the end. */
fun <T> sortedByPing(items: List<T>, ping: (T) -> Long?): List<T> =
    items.sortedBy { item -> ping(item)?.takeIf { it > 0L } ?: Long.MAX_VALUE }

/** True when both lists show the same entries, in whatever order. */
internal fun <T> sameEntries(first: List<T>, second: List<T>, id: (T) -> String): Boolean =
    first.size == second.size && first.mapTo(HashSet(first.size), id).containsAll(second.map(id))

/** Knows whether a finger is on the list. Attach it with [watchTouch] to the list itself. */
@Stable
class ListTouch {
    var pressed by mutableStateOf(false)
        internal set
}

fun Modifier.watchTouch(touch: ListTouch): Modifier = pointerInput(touch) {
    awaitEachGesture {
        try {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touch.pressed = true
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        } finally {
            touch.pressed = false
        }
    }
}

/** The finger must have been off the list this long before rows may move. */
private const val QUIET_MS = 900L

/**
 * Holds back a new order of [latest] until nobody is touching the list, so rows never move under
 * a finger. A new automatic order also waits until the list is at its top. Added or removed
 * entries and a new [choice] of the user (such as the sort chip) apply at once.
 *
 * @param userRuns counts runs the user asked for; after such a run the list returns to its top
 */
@Composable
fun <T> rememberSettledOrder(
    latest: List<T>,
    listState: LazyListState,
    touch: ListTouch,
    userRuns: Int,
    choice: Any?,
    id: (T) -> String,
): List<T> {
    var held by remember { mutableStateOf(latest) }
    var heldChoice by remember { mutableStateOf(choice) }
    var seenRuns by remember { mutableStateOf(userRuns) }
    val applyNow = remember(latest, choice, held) {
        held !== latest && (choice != heldChoice || !sameEntries(held, latest, id))
    }
    LaunchedEffect(latest, choice, userRuns) {
        val asked = userRuns != seenRuns
        if (held === latest && !asked) return@LaunchedEffect
        if (!applyNow) {
            awaitQuiet {
                !touch.pressed && !listState.isScrollInProgress &&
                        (asked || listState.firstVisibleItemIndex == 0)
            }
        }
        // Lists follow their first visible row by key, so without this the top would scroll away.
        if (asked || choice != heldChoice || listState.firstVisibleItemIndex == 0) listState.requestScrollToItem(0)
        held = latest
        heldChoice = choice
        seenRuns = userRuns
    }
    return if (applyNow) latest else held
}

/** Returns once [isQuiet] has stayed true for [QUIET_MS]. */
private suspend fun awaitQuiet(isQuiet: () -> Boolean) {
    while (true) {
        snapshotFlow(isQuiet).first { it }
        withTimeoutOrNull(QUIET_MS) { snapshotFlow(isQuiet).first { !it } } ?: return
    }
}
