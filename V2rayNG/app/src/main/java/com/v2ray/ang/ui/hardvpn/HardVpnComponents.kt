package com.v2ray.ang.ui.hardvpn

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import java.util.Locale

/*
 * Shared HardVPN surfaces. Every screen is built from these, so card geometry, type scale,
 * icon weight and interaction feedback stay the same across the app.
 */

/** Page frame: brand background, safe insets, keyboard-aware content and pinned bottom bars. */
@Composable
fun HardVpnPage(
    backdrop: @Composable BoxScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = Navy, contentColor = Color.White) {
        Box(content = backdrop)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )
                )
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 640.dp)
                    .fillMaxWidth(),
                content = content,
            )
            bottomBar()
        }
    }
}

/** Digits with units: always left-to-right, with equal digit widths so values do not jitter. */
@Composable
fun NumberText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.SemiBold,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        style = LocalTextStyle.current.copy(
            textDirection = TextDirection.Ltr,
            fontFeatureSettings = "tnum",
        ),
    )
}

/** Base card used by every HardVPN list and information block. */
@Composable
fun HardVpnCard(
    modifier: Modifier = Modifier,
    color: Color = CardColor,
    border: BorderStroke? = CardBorder,
    shape: androidx.compose.ui.graphics.Shape = CardShape,
    content: @Composable () -> Unit,
) {
    Surface(modifier = modifier, shape = shape, color = color, border = border) {
        content()
    }
}

@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (onBack == null) 20.dp else 6.dp, end = 18.dp)
            .heightIn(min = 68.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            val label = stringResource(R.string.hv_action_back)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                DrawIcon(AppIcon.Back, Color.White, Modifier.size(24.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                color = Color.White,
                fontSize = 21.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (action != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), content = action)
        }
    }
}

/** Square header control: 44dp artwork inside a 48dp touch target. */
@Composable
fun HeaderIconButton(
    icon: AppIcon,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = LightBlue,
    container: Color = ControlColor,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .padding(2.dp)
            .clip(ControlShape)
            .background(container)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        DrawIcon(icon, if (enabled) tint else tint.copy(alpha = 0.35f), Modifier.size(20.dp))
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        color = LightBlue,
        fontSize = 13.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/** Four-bar signal meter driven only by a real measured ping. */
@Composable
fun SignalBars(pingMs: Long?, modifier: Modifier = Modifier) {
    val activeBars = activeSignalBars(pingMs)
    val activeColor = pingColor(pingMs)
    Canvas(modifier = modifier) {
        for (bar in 0..3) {
            val barHeight = size.height * (0.4f + bar * 0.2f)
            drawRoundRect(
                color = if (bar < activeBars) activeColor else Color(0xFF33415F),
                topLeft = Offset(bar * size.width / 3.7f, size.height - barHeight),
                size = Size(size.width / 5.5f, barHeight),
                cornerRadius = CornerRadius(1.dp.toPx()),
            )
        }
    }
}

/** Keeps the signal meters of a list in one column whatever the number of digits. */
val PingColumnWidth = 50.dp

/** Measured latency with its signal meter, read by TalkBack as one value. */
@Composable
fun PingBadge(
    pingMs: Long?,
    modifier: Modifier = Modifier,
    valueMinWidth: Dp = 0.dp,
    gap: Dp = 13.dp,
    fontSize: TextUnit = 13.sp,
    showBars: Boolean = true,
) {
    val measured = pingMs?.takeIf { it > 0L }
    val spoken = if (measured == null) {
        stringResource(R.string.hv_ping_unknown)
    } else {
        stringResource(R.string.hv_ping_value, measured.toInt())
    }
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (showBars) SignalBars(pingMs = measured, modifier = Modifier.size(width = 18.dp, height = 13.dp))
        Box(Modifier.widthIn(min = valueMinWidth), contentAlignment = Alignment.CenterEnd) {
            NumberText(text = pingLabel(measured), color = pingColor(measured), fontSize = fontSize)
        }
    }
}

/**
 * Decoded flags, shared by all lists. Compose does not cache bitmaps between rows, so without
 * this every row scrolled into view would decode its flag again on the main thread.
 */
private object FlagCache {
    private val bitmaps = LruCache<String, ImageBitmap>(32)

    fun get(context: Context, countryCode: String?): ImageBitmap? {
        val name = flagDrawableName(countryCode) ?: return null
        bitmaps.get(name)?.let { return it }
        // Resource shrinking is off; if it is ever enabled, keep @drawable/flag_* explicitly.
        val id = context.resources.getIdentifier(name, "drawable", context.packageName)
        if (id == 0) return null
        return ImageBitmap.imageResource(context.resources, id).also { bitmaps.put(name, it) }
    }
}

/** Country in the app's language, or null when the location is unknown. */
@Composable
fun countryName(countryCode: String?): String? {
    val locale = LocalConfiguration.current.locales[0]
    return remember(countryCode, locale) {
        countryCode?.let { Locale.forLanguageTag("und-$it").getDisplayCountry(locale) }?.ifBlank { null }
    }
}

/** Round country flag, or a globe when the location is unknown. Decorative: rows carry the name. */
@Composable
fun CountryFlagChip(
    countryCode: String?,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val context = LocalContext.current
    val flag = remember(countryCode) { FlagCache.get(context, countryCode) }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(SelectedCardColor)
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (flag != null) {
            Image(
                bitmap = flag,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            DrawIcon(AppIcon.Globe, LightBlue, Modifier.size(size * 0.52f))
        }
    }
}

private val DragonBadgeDisc = Brush.verticalGradient(listOf(Color(0xFF241216), Color(0xFF0A0A0D)))

/** The WireGuard dragon, a small copy of the big round button. Its profiles have no known country. */
@Composable
fun WireGuardBadge(size: Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .background(DragonBadgeDisc, CircleShape)
            .border(1.25.dp, Color(0xFFE0303A), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_wireguard_dragon_small),
            contentDescription = null,
            modifier = Modifier.size(size * 0.72f),
        )
    }
}

/** "HardVPN" with its second half in the section's colour. */
@Composable
fun BrandName(accent: Color, modifier: Modifier = Modifier) {
    Text(
        text = buildAnnotatedString {
            append("Hard")
            withStyle(SpanStyle(color = accent)) { append("VPN") }
        },
        modifier = modifier,
        color = Color.White,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** One server in any list. Only safe fields are accepted; no technical detail can be shown. */
@Composable
fun ServerRow(
    name: String,
    countryCode: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    val shape = remember { RoundedCornerShape(16.dp) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (selected) {
                    Modifier
                        .background(SelectedCardColor)
                        .border(1.dp, ElectricBlue.copy(alpha = 0.6f), shape)
                } else Modifier
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 62.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountryFlagChip(countryCode = countryCode, size = 38.dp)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 13.dp),
        ) {
            Text(
                text = name,
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (caption != null) {
                Text(
                    text = caption,
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
internal fun ConnectBarLayout(
    serverName: String?,
    countryCode: String?,
    caption: String,
    connected: Boolean,
    button: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF081024)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        Row(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountryFlagChip(countryCode = countryCode, size = 38.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = serverName ?: stringResource(R.string.hv_server_none),
                    color = Color.White,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = caption,
                    color = if (connected) HardGreen else Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            button()
        }
    }
}

@Composable
fun HardVpnBottomNavigation(
    selected: HardVpnDestination,
    compact: Boolean,
    onSelect: (HardVpnDestination) -> Unit,
    background: Color = NavigationColor,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(background),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = if (compact) 2.dp else 7.dp)
        ) {
            HardVpnDestination.entries.forEach { destination ->
                NavigationItem(
                    destination = destination,
                    selected = selected == destination,
                    onClick = { onSelect(destination) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun NavigationItem(
    destination: HardVpnDestination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = when (destination) {
        HardVpnDestination.Home -> AppIcon.Home
        HardVpnDestination.ExploreVpn -> AppIcon.Globe
        HardVpnDestination.WireGuard -> null
        HardVpnDestination.OpenVpn -> AppIcon.OpenVpn
    }
    val title = stringResource(
        when (destination) {
            HardVpnDestination.Home -> R.string.hv_nav_home
            HardVpnDestination.ExploreVpn -> R.string.hv_nav_explore
            HardVpnDestination.WireGuard -> R.string.hv_nav_wireguard
            HardVpnDestination.OpenVpn -> R.string.hv_nav_openvpn
        }
    )
    val violet = destination == HardVpnDestination.WireGuard
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(width = 58.dp, height = 31.dp)
                .then(
                    if (selected) {
                        Modifier.background(
                            if (violet) Color(0xFF7B35D8) else Color(0xFF1F5BFF),
                            CircleShape,
                        )
                    } else Modifier
                ),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (selected) Color.White else Muted
            if (icon != null) {
                DrawIcon(icon = icon, color = tint, modifier = Modifier.size(21.dp))
            } else {
                // One colour like the other icons; the shaded dragon is unreadable at this size.
                Image(
                    painter = painterResource(R.drawable.ic_wireguard_dragon_small),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    colorFilter = ColorFilter.tint(tint),
                )
            }
        }
        Text(
            text = title,
            color = if (selected) Color.White else Muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** 34dp pill artwork centred in a 48dp touch target. */
internal fun Modifier.pill(color: Color): Modifier = this
    .heightIn(min = 48.dp)
    .padding(vertical = 7.dp)
    .background(color, CircleShape)
    .heightIn(min = 34.dp)
    .padding(horizontal = 14.dp)

/** Selectable filter pill used above the lists. */
@Composable
fun ChoiceChip(
    text: String,
    icon: AppIcon?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .pill(if (selected) Color(0xFF14306F) else ControlColor),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val color = if (selected) Color.White else Muted
        if (icon != null) DrawIcon(icon, color, Modifier.size(15.dp))
        Text(text = text, color = color, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1)
    }
}

/** Rounded single-line input used by the source, DNS and rename sheets. */
@Composable
fun HardVpnTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    minHeight: Dp = 52.dp,
    contentDescription: String? = null,
) {
    val shape = remember { RoundedCornerShape(16.dp) }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else Modifier
            ),
        singleLine = singleLine,
        textStyle = TextStyle(
            color = Color.White,
            fontFamily = HardVpnFont,
            fontSize = 14.sp,
        ),
        cursorBrush = SolidColor(LightBlue),
        keyboardOptions = KeyboardOptions(imeAction = imeAction, keyboardType = keyboardType),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight)
                    .clip(shape)
                    .background(CardColor)
                    .border(1.dp, Hairline, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = Muted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val clearLabel = stringResource(R.string.hv_action_clear_search)
    val shape = remember { RoundedCornerShape(16.dp) }
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = placeholder },
        singleLine = true,
        textStyle = TextStyle(
            color = Color.White,
            fontFamily = HardVpnFont,
            fontSize = 14.sp,
        ),
        cursorBrush = SolidColor(LightBlue),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(CardColor)
                    .border(1.dp, Hairline, shape)
                    .padding(start = 14.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DrawIcon(AppIcon.Search, LightBlue, Modifier.size(19.dp))
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = Muted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                                                onClick = { onQueryChange("") },
                            )
                            .semantics { contentDescription = clearLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        DrawIcon(AppIcon.Close, Muted, Modifier.size(16.dp))
                    }
                }
            }
        },
    )
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    outlined: Boolean = false,
    destructive: Boolean = false,
    sidePadding: Dp = 18.dp,
    fill: Brush = PrimaryBrush,
) {
    val shape = remember { RoundedCornerShape(16.dp) }
    val contentColor = when {
        !enabled -> Muted.copy(alpha = 0.6f)
        destructive -> Danger
        outlined -> LightBlue
        else -> Color.White
    }
    Box(
        modifier = modifier
            .clip(shape)
            .then(
                when {
                    !enabled -> Modifier.background(ControlColor)
                    destructive -> Modifier.background(Color(0xFF3A1D26))
                    outlined -> Modifier.border(1.dp, ElectricBlue.copy(alpha = 0.6f), shape)
                    else -> Modifier.background(fill)
                }
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = sidePadding, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun EmptyState(
    icon: AppIcon,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(ControlColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            DrawIcon(icon, LightBlue, Modifier.size(30.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 17.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 21.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun InfoBanner(message: String, isError: Boolean, onDismiss: () -> Unit) {
    val accent = if (isError) Danger else LightBlue
    Surface(
        onClick = onDismiss,
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = if (isError) Color(0xFF2A1720) else Color(0xFF12244A),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawIcon(AppIcon.Info, accent, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.hv_action_ok),
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardColor,
        titleContentColor = Color.White,
        textContentColor = Muted,
        title = { Text(text = title, fontWeight = FontWeight.Bold) },
        text = { Text(text = message, lineHeight = 20.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmLabel,
                    color = if (destructive) Danger else LightBlue,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.hv_action_cancel), color = Muted)
            }
        },
    )
}
