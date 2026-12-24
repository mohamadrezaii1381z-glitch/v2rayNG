package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

private const val ICON_GRID = 24f

/**
 * HardVPN line icons on a 24-unit grid with one stroke weight and round joins.
 * [mirrored] icons point along the reading direction and flip in right-to-left layouts.
 */
enum class AppIcon(pathData: String, val mirrored: Boolean = false) {
    Shield("M12 3L19.5 5.8V11.5C19.5 16.1 16.4 19.5 12 21C7.6 19.5 4.5 16.1 4.5 11.5V5.8Z M8.8 12L11.1 14.3L15.3 9.9"),
    Download("M12 4.5V18.5 M6 12.5L12 18.5L18 12.5"),
    Upload("M12 19.5V5.5 M6 11.5L12 5.5L18 11.5"),
    Globe("M12 3A9 9 0 1 0 12 21A9 9 0 1 0 12 3Z M3 12H21 M12 3C14.5 5.6 15.8 8.7 15.8 12S14.5 18.4 12 21C9.5 18.4 8.2 15.3 8.2 12S9.5 5.6 12 3Z"),
    Lock("M7 10.5H17A1.5 1.5 0 0 1 18.5 12V19A1.5 1.5 0 0 1 17 20.5H7A1.5 1.5 0 0 1 5.5 19V12A1.5 1.5 0 0 1 7 10.5Z M8.2 10.5V7.3A3.8 3.8 0 0 1 15.8 7.3V10.5"),
    Bolt("M13 3L5 13.5H11L10 21L18.5 10.5H12.5Z"),
    Chevron("M9 5.5L15.5 12L9 18.5", mirrored = true),
    Back("M15 5.5L8.5 12L15 18.5", mirrored = true),
    Search("M11 4A7 7 0 1 0 11 18A7 7 0 1 0 11 4Z M16.2 16.2L20.5 20.5"),
    Close("M6 6L18 18 M18 6L6 18"),
    Home("M3.5 10.5L12 3.5L20.5 10.5V19A1.5 1.5 0 0 1 19 20.5H5A1.5 1.5 0 0 1 3.5 19Z M9.5 20.5V14.5H14.5V20.5"),
    Plus("M12 5V19 M5 12H19"),
    Trash("M4.5 6.5H19.5 M9 6.5V4H15V6.5 M6.5 6.5L7.4 20H16.6L17.5 6.5 M10.3 10.5V16 M13.7 10.5V16"),
    Edit("M4 20L5 15.8L15.8 5A2 2 0 0 1 18.8 5L19 5.2A2 2 0 0 1 19 8.2L8.2 19Z M13.8 7L17 10.2"),
    Refresh("M20 11A8 8 0 0 0 5.7 7L4 9 M4 4.5V9H8.5 M4 13A8 8 0 0 0 18.3 17L20 15 M20 19.5V15H15.5"),
    Check("M5 12.5L10 17.5L19.5 7.5"),
    Heart("M12 20C5 15.5 3.5 12 3.5 9A4.5 4.5 0 0 1 12 6.8A4.5 4.5 0 0 1 20.5 9C20.5 12 19 15.5 12 20Z"),
    Info("M12 3A9 9 0 1 0 12 21A9 9 0 1 0 12 3Z M12 11V16.5 M12 7.6V7.7"),
    Power("M12 3.5V11.5 M7 6.3A8 8 0 1 0 17 6.3"),
    Gauge("M4.9 18A9 9 0 1 1 19.1 18 M12 13.5L15.8 9"),
    Layers("M12 3.5L3.5 8L12 12.5L20.5 8Z M3.5 12L12 16.5L20.5 12 M3.5 16L12 20.5L20.5 16"),
    Crown("M4.2 17.5L3 7.5L8 11.3L12 5L16 11.3L21 7.5L19.8 17.5Z"),
    Sort("M4 7H20 M4 12H15 M4 17H10", mirrored = true),
    Paste("M9 4.5H6.5A1.5 1.5 0 0 0 5 6V19A1.5 1.5 0 0 0 6.5 20.5H17.5A1.5 1.5 0 0 0 19 19V6A1.5 1.5 0 0 0 17.5 4.5H15 M9 3H15V6.5H9Z"),
    OpenVpn("M12 3A9 9 0 0 1 15.2 20.4L13.7 15.3A3.7 3.7 0 1 0 10.3 15.3L8.8 20.4A9 9 0 0 1 12 3Z");

    /** Parsed on first use and shared by every place that draws this icon. */
    internal val path: Path by lazy(LazyThreadSafetyMode.NONE) {
        PathParser().parsePathString(pathData).toPath()
    }
}

/** Decorative by design: the clickable parent owns the accessible name. */
@Composable
fun DrawIcon(
    icon: AppIcon,
    color: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Float = 1.8f,
) {
    val flip = icon.mirrored && LocalLayoutDirection.current == LayoutDirection.Rtl
    val stroke = remember(strokeWidth) {
        Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    Canvas(modifier = modifier) {
        withTransform({
            if (flip) scale(scaleX = -1f, scaleY = 1f)
            scale(size.width / ICON_GRID, size.height / ICON_GRID, pivot = Offset.Zero)
        }) {
            drawPath(icon.path, color, style = stroke)
        }
    }
}
