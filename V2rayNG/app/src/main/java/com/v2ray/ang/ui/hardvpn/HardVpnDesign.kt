package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import java.text.Normalizer
import java.util.Locale

/*
 * HardVPN visual identity, taken from the logo: near-black navy, electric blue and cyan.
 * Keep these values in one place: every HardVPN surface must stay visually consistent.
 */

val Navy = Color(0xFF030816)
val NavigationColor = Color(0xFF060D20)
val CardColor = Color(0xFF0C1530)
val SelectedCardColor = Color(0xFF10224F)
val ControlColor = Color(0xFF0E1934)
val Hairline = Color(0x14FFFFFF)
val Muted = Color(0xFF98A8C8)
val ElectricBlue = Color(0xFF1A5CFF)
val BrandCyan = Color(0xFF17C8FF)
val LightBlue = Color(0xFF8FC2FF)
val HardGreen = Color(0xFF28D79C)
val Gold = Color(0xFFF4D28A)
val Danger = Color(0xFFFF9DAF)

val CardShape = RoundedCornerShape(20.dp)
val ControlShape = RoundedCornerShape(14.dp)
val CardBorder = BorderStroke(1.dp, Hairline)

val DownloadAccent = BrandCyan
val UploadAccent = Color(0xFF8FA6FF)

val PrimaryBrush = Brush.horizontalGradient(listOf(Color(0xFF1246FF), Color(0xFF0A8DFF)))

/** Covers Latin and Persian/Arabic; other scripts fall back to the system font per glyph. */
val HardVpnFont = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
)

private val HardVpnColors = darkColorScheme(
    primary = ElectricBlue,
    onPrimary = Color.White,
    background = Navy,
    onBackground = Color.White,
    surface = CardColor,
    onSurface = Color.White,
    surfaceContainerHigh = CardColor,
    onSurfaceVariant = Muted,
    outline = Hairline,
    error = Danger,
)

private val HardVpnTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontFamily = HardVpnFont),
        titleLarge = titleLarge.copy(fontFamily = HardVpnFont),
        bodyLarge = bodyLarge.copy(fontFamily = HardVpnFont, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(fontFamily = HardVpnFont, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontFamily = HardVpnFont, letterSpacing = 0.sp),
    )
}

/** HardVPN is always dark and branded, whatever the system theme or dynamic colour says. */
@Composable
fun HardVpnTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = HardVpnColors, typography = HardVpnTypography, content = content)
}

/** Power button animation timings, kept from the design source. */
const val POWER_COLOR_MS = 600
const val RING_ROTATION_MS = 1_400

/** Minimum delay between two traffic samples; the daemon is not polled while hidden. */
const val TRAFFIC_SAMPLE_INTERVAL_MS = 2_000L

private val CombiningMarks = Regex("\\p{M}+")

/**
 * Locale-insensitive search key. Built once per row so filtering hundreds of
 * servers never re-normalises text during scrolling.
 */
fun searchKey(value: String): String = CombiningMarks.replace(
    Normalizer.normalize(value, Normalizer.Form.NFD), ""
).lowercase(Locale.ROOT)

/** Human readable speed; never shows a fabricated value, "—" when there is no sample. */
fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "0 B/s"
    val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
    var value = bytesPerSecond.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return if (index == 0) "${value.toLong()} ${units[index]}"
    else String.format(Locale.US, "%.1f %s", value, units[index])
}

/** Session totals, shown small under the speed cards. */
fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return if (index == 0) "${value.toLong()} ${units[index]}"
    else String.format(Locale.US, "%.1f %s", value, units[index])
}

fun formatDuration(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    return String.format(
        Locale.US,
        "%02d:%02d:%02d",
        safe / 3600L,
        (safe % 3600L) / 60L,
        safe % 60L
    )
}

fun pingLabel(pingMs: Long?): String =
    pingMs?.takeIf { it > 0L }?.let { "$it ms" } ?: "—"

fun pingColor(pingMs: Long?): Color = when {
    pingMs == null || pingMs <= 0L -> Muted
    pingMs < 100L -> HardGreen
    pingMs < 200L -> LightBlue
    else -> Gold
}

/** Four-bar signal meter driven by the measured ping. */
fun activeSignalBars(pingMs: Long?): Int = when {
    pingMs == null || pingMs <= 0L -> 0
    pingMs < 60L -> 4
    pingMs < 100L -> 3
    pingMs < 150L -> 2
    else -> 1
}
