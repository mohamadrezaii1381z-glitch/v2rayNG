package com.v2ray.ang.ui.hardvpn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Colours of the map page in one engine state. */
@Immutable
class MapTint(val glow: Color, val sky: Color, val base: Color, val dots: Color, val accent: Color)

/** Map page theme: [idle] until the tunnel is up, then [connected]. */
@Immutable
class MapTheme(
    val idle: MapTint,
    val connected: MapTint,
    val sheetTop: Color,
    val sheet: Color,
    val action: Color,
)

val HomeMapTheme = MapTheme(
    idle = MapTint(Color(0xFF1C4FB8), Color(0xFF0D2A68), Color(0xFF050C1D), Color(0xFF3D68BE), Color(0xFF2F7BFF)),
    connected = MapTint(Color(0xFF13906F), Color(0xFF07383F), Color(0xFF050C1D), Color(0xFF2C8580), Color(0xFF22DFA0)),
    sheetTop = Color(0xFF101D40),
    sheet = Color(0xFF080F24),
    action = Color(0xFF7DB4FF),
)

private val VioletTint =
    MapTint(Color(0xFF6A2BC4), Color(0xFF2A1056), Color(0xFF0B0518), Color(0xFF7443C4), Color(0xFFB768FF))

val WireGuardMapTheme = MapTheme(
    idle = VioletTint,
    connected = VioletTint,
    sheetTop = Color(0xFF1B0F38),
    sheet = Color(0xFF0D0720),
    action = Color(0xFFD7A8FF),
)

/** One dot per 6.4dp on a phone; wider windows enlarge the map instead of adding dots. */
private val DotSpacing = 6.4.dp
private const val DESIGN_WIDTH = 393f
private const val DOT_RADIUS = 0.32f
private const val COUNTRY_DOT_RADIUS = 0.39f

/** The drawn area around the focus. Beyond it the map has faded out completely. */
private val MapAbove = 300.dp
private val MapBelow = 290.dp

private data class MapKey(val country: String?, val width: Int, val spacing: Float, val above: Int, val below: Int)

/** Alpha-only picture of the land, and the dots of the highlighted country relative to the focus. */
private class MapPicture(val land: ImageBitmap, val country: List<Offset>)

/**
 * The map is drawn into one alpha bitmap per country and size, off the main thread, and then only
 * tinted. A frame therefore costs one textured rectangle, however many dots are visible.
 */
private object MapPictures {
    private val cache = LruCache<MapKey, MapPicture>(3)
    private var grid: WorldGrid? = null

    fun cached(key: MapKey): MapPicture? = cache.get(key)

    suspend fun load(context: Context, key: MapKey): MapPicture = cached(key) ?: withContext(Dispatchers.Default) {
        render(world(context), key).also { cache.put(key, it) }
    }

    @Synchronized
    private fun world(context: Context): WorldGrid = grid
        ?: WorldGrid.parse(context.resources.openRawResource(R.raw.hardvpn_world)).also { grid = it }

    private fun render(world: WorldGrid, key: MapKey): MapPicture {
        val bitmap = Bitmap.createBitmap(key.width, key.above + key.below, Bitmap.Config.ALPHA_8)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val country = ArrayList<Offset>()
        val centreX = key.width / 2f
        val spacing = key.spacing
        world.forEachDot(
            centre = world.centreOf(key.country) ?: WorldGrid.DefaultCentre,
            countryCode = key.country,
            side = centreX / spacing + 1f,
            above = key.above / spacing,
            below = key.below / spacing,
        ) { dx, dy, ofCountry ->
            val x = dx * spacing
            val y = dy * spacing
            if (ofCountry) {
                country += Offset(x, y)
            } else {
                val far = hypot(x / (centreX * 1.45f), y / (if (y < 0) key.above else key.below))
                paint.alpha = (255 * (1.06f - far).coerceIn(0f, 1f)).roundToInt()
                if (paint.alpha > 6) canvas.drawCircle(centreX + x, key.above + y, spacing * DOT_RADIUS, paint)
            }
        }
        return MapPicture(bitmap.asImageBitmap(), country)
    }
}

/**
 * Dotted world map centred on [countryCode] at [focusY], with the page's light behind it. The
 * country is only highlighted when the app knows it. [connected] is read while drawing, so the
 * colour change never recomposes anything.
 */
@Composable
private fun WorldMap(
    countryCode: String?,
    theme: MapTheme,
    connected: State<Float>,
    width: Dp,
    focusY: Dp,
    modifier: Modifier = Modifier,
    strength: Float = 1f,
) {
    val context = LocalContext.current.applicationContext
    val key = with(LocalDensity.current) {
        val scale = (width.value / DESIGN_WIDTH).coerceIn(0.85f, 1.7f)
        MapKey(
            country = countryCode,
            width = width.roundToPx().coerceAtLeast(1),
            spacing = DotSpacing.toPx() * scale,
            above = (MapAbove * scale).roundToPx(),
            below = (MapBelow * scale).roundToPx(),
        )
    }
    // The previous map stays visible until the next one is ready.
    var picture by remember { mutableStateOf(MapPictures.cached(key)) }
    val appear = remember { Animatable(if (picture == null) 0f else 1f) }
    LaunchedEffect(key) {
        picture = MapPictures.load(context, key)
        appear.animateTo(1f, tween(260))
    }
    val idleTint = remember(theme) { ColorFilter.tint(theme.idle.dots) }
    val connectedTint = remember(theme) { ColorFilter.tint(theme.connected.dots) }
    Box(
        // Kept as one texture: redrawing something above the map then costs a single copy.
        modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
            val centre = Offset(size.width / 2f, focusY.toPx())
            val idle = lightBrush(theme.idle, centre, key.above.toFloat())
            val lit = lightBrush(theme.connected, centre, key.above.toFloat())
            onDrawBehind {
                val on = connected.value
                drawRect(theme.idle.base)
                if (on < 1f) drawRect(idle, alpha = strength)
                if (on > 0f) drawRect(lit, alpha = on * strength)
                val map = picture ?: return@onDrawBehind
                val topLeft = Offset(centre.x - map.land.width / 2f, centre.y - key.above)
                val visible = appear.value * strength
                if (on < 1f) drawImage(map.land, topLeft, visible * (1f - on), colorFilter = idleTint)
                if (on > 0f) drawImage(map.land, topLeft, visible * on, colorFilter = connectedTint)
                if (map.country.isNotEmpty()) {
                    translate(centre.x, centre.y) {
                        drawPoints(
                            points = map.country,
                            pointMode = PointMode.Points,
                            color = lerp(theme.idle.accent, theme.connected.accent, on),
                            strokeWidth = key.spacing * COUNTRY_DOT_RADIUS * 2f,
                            cap = StrokeCap.Round,
                            alpha = visible,
                        )
                    }
                }
            }
        }
    )
}

private fun lightBrush(tint: MapTint, centre: Offset, radius: Float): Brush = Brush.radialGradient(
    0f to tint.glow.copy(alpha = 0.95f),
    0.42f to tint.sky,
    1f to tint.base,
    center = centre,
    radius = radius * 1.25f,
)

private val HeaderHeight = 60.dp
private val SheetRadius = 34.dp
private val SheetShape = RoundedCornerShape(topStart = SheetRadius, topEnd = SheetRadius)
private val SheetRim = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.17f),
    1f to Color.White.copy(alpha = 0f),
    endY = 160f,
)

private fun Modifier.sheet(theme: MapTheme): Modifier = this
    .background(
        Brush.verticalGradient(0f to theme.sheetTop, 0.7f to theme.sheet, 1f to theme.sheet),
        SheetShape,
    )
    .border(1.dp, SheetRim, SheetShape)

/**
 * Map page of Home and WireGuard: the map with its marker above a sheet of controls. The sheet
 * takes the height it needs and the map gets the rest; when a small screen or a large font leaves
 * too little, the page scrolls. Short, wide windows place the two side by side.
 */
@Composable
fun MapPage(
    theme: MapTheme,
    countryCode: String?,
    connected: Boolean,
    destination: HardVpnDestination,
    onDestination: (HardVpnDestination) -> Unit,
    header: @Composable () -> Unit,
    marker: @Composable (diameter: Dp) -> Unit,
    markerDiameter: Dp,
    caption: @Composable ColumnScope.() -> Unit,
    captionHeight: Dp,
    sheet: @Composable ColumnScope.() -> Unit,
) {
    val on = animateFloatAsState(
        targetValue = if (connected) 1f else 0f,
        animationSpec = tween(POWER_COLOR_MS, easing = FastOutSlowInEasing),
        label = "mapConnected",
    )
    Surface(modifier = Modifier.fillMaxSize(), color = theme.sheet, contentColor = Color.White) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val pageWidth = maxWidth
                val pageHeight = maxHeight
                val statusBar = WindowInsets.safeDrawing.only(WindowInsetsSides.Top).asPaddingValues().calculateTopPadding()
                val sideBySide = pageWidth > pageHeight && pageHeight < 480.dp
                val stageWidth = if (sideBySide) pageWidth * 0.46f else pageWidth
                // Short pages get a smaller marker so that the connect button stays in view.
                val diameter = when {
                    pageHeight < 500.dp -> minOf(markerDiameter * 0.56f, 94.dp)
                    pageHeight < 620.dp -> minOf(markerDiameter * 0.8f, 126.dp)
                    else -> markerDiameter
                }
                val group = diameter + captionHeight
                val top = statusBar + HeaderHeight

                val stage: @Composable (Modifier) -> Unit = { modifier ->
                    BoxWithConstraints(modifier.clipToBounds()) {
                        val gap = ((maxHeight - top - group - SheetRadius) / 2).coerceAtLeast(0.dp)
                        WorldMap(
                            countryCode = countryCode,
                            theme = theme,
                            connected = on,
                            width = stageWidth,
                            focusY = top + gap + diameter / 2,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                    .widthIn(max = 640.dp)
                                    .padding(top = statusBar)
                                    .height(HeaderHeight),
                                contentAlignment = Alignment.Center,
                            ) { header() }
                            Spacer(Modifier.height(gap))
                            marker(diameter)
                            caption()
                        }
                    }
                }
                val controls: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier.sheet(theme), horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(
                            modifier = Modifier
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .widthIn(max = 520.dp)
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            content = sheet,
                        )
                    }
                }

                if (sideBySide) {
                    Row(Modifier.fillMaxSize()) {
                        stage(Modifier.size(stageWidth, pageHeight))
                        controls(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .padding(top = statusBar)
                                .verticalScroll(rememberScrollState())
                                .heightIn(min = pageHeight - statusBar)
                        )
                    }
                } else {
                    StageAndSheet(
                        pageHeight = pageHeight,
                        minStageHeight = top + group + SheetRadius + 8.dp,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        stage = { stage(Modifier) },
                        sheet = { controls(Modifier) },
                    )
                }
            }
            HardVpnBottomNavigation(
                selected = destination,
                compact = false,
                onSelect = onDestination,
                background = theme.sheet,
            )
        }
    }
}

@Composable
private fun StageAndSheet(
    pageHeight: Dp,
    minStageHeight: Dp,
    modifier: Modifier,
    stage: @Composable () -> Unit,
    sheet: @Composable () -> Unit,
) {
    Layout(contents = listOf(stage, sheet), modifier = modifier) { (stages, sheets), constraints ->
        val overlap = SheetRadius.roundToPx()
        val wide = constraints.copy(minWidth = constraints.maxWidth, minHeight = 0)
        val panel = sheets.first().measure(wide)
        val stageHeight = maxOf(pageHeight.roundToPx() - panel.height + overlap, minStageHeight.roundToPx())
        val map = stages.first().measure(wide.copy(minHeight = stageHeight, maxHeight = stageHeight))
        layout(constraints.maxWidth, stageHeight - overlap + panel.height) {
            map.place(0, 0)
            panel.place(0, stageHeight - overlap)
        }
    }
}

private val StripFade = Brush.verticalGradient(0.35f to Navy.copy(alpha = 0f), 1f to Navy)

/** The quiet map strip behind the title of a list page, so all four sections share one look. */
@Composable
fun BoxScope.MapStrip() {
    val off = remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(220.dp)) {
        WorldMap(
            countryCode = null,
            theme = HomeMapTheme,
            connected = off,
            width = maxWidth,
            focusY = 90.dp,
            modifier = Modifier.fillMaxSize().clipToBounds(),
            strength = 0.75f,
        )
        Box(Modifier.fillMaxSize().background(StripFade))
    }
}

/** Rounded sheet that carries the content of a list page over the [MapStrip]. */
@Composable
fun ColumnScope.ListSheet(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(top = 6.dp)
            .sheet(HomeMapTheme)
            .padding(top = 16.dp),
        content = content,
    )
}

/**
 * Marker of the server on the map: its flag in a white rim and a ring that follows the engine
 * state. A tap does what the large connect button does at that moment.
 */
@Composable
fun FlagMarker(
    countryCode: String,
    phase: ConnectionPhase,
    animate: Boolean,
    diameter: Dp,
    onClick: () -> Unit,
) {
    MarkerRing(HomeRing, phase, animate, diameter, onClick) {
        Box(
            Modifier.size(diameter * 0.6f).background(Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            CountryFlagChip(countryCode = countryCode, size = diameter * 0.52f)
        }
    }
}

/** Marker of the automatic server: the lightning, before any server is known. */
@Composable
fun AutoMarker(phase: ConnectionPhase, animate: Boolean, diameter: Dp, onClick: () -> Unit) {
    MarkerRing(HomeRing, phase, animate, diameter, onClick) {
        val disc = diameter * 0.84f
        Box(
            Modifier.size(disc).background(AutoDisc, CircleShape).border(1.dp, AutoRim, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AutoBolt(disc * 0.62f)
        }
    }
}

/** The same lightning for cards and tiles. */
@Composable
fun AutoBadge(size: Dp) {
    Box(
        Modifier.size(size).background(AutoDisc, CircleShape).border(1.dp, AutoRim, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AutoBolt(size * 0.6f)
    }
}

private val AutoDisc = Brush.verticalGradient(listOf(Color(0xFF2456D6), Color(0xFF0C1E55)))
private val AutoRim = Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x14FFFFFF)))
private val DragonDisc = Brush.verticalGradient(listOf(Color(0xFF1C1D21), Color(0xFF060607)))
private val DragonRim = Brush.verticalGradient(listOf(Color(0x38FFFFFF), Color(0x05FFFFFF)))
private val MarkDisc = Brush.verticalGradient(listOf(Color(0xFF12307A), Color(0xFF081433)))

/**
 * Look of the ring around a marker. [shade] darkens the map between ring and disc; [glow] is a
 * light that fades out around the ring, instead of the flat halo.
 */
@Immutable
private class RingTint(
    val idle: Color,
    val connected: Color,
    val line: Float = 0.6f,
    val lineWidth: Dp = 1.5.dp,
    val shade: Float = 0f,
    val glow: Boolean = false,
)

private val HomeRing = RingTint(HomeMapTheme.idle.accent, HomeMapTheme.connected.accent)

/** Red until the tunnel is up, then the same green as everywhere else in the app. */
private val DragonRing =
    RingTint(Color(0xFFFF3040), HomeMapTheme.connected.accent, line = 1f, lineWidth = 2.dp, shade = 0.45f, glow = true)

/** Marker without a place: the dragon for WireGuard, the logo when the country is unknown. */
@Composable
fun EmblemMarker(
    dragon: Boolean,
    phase: ConnectionPhase,
    animate: Boolean,
    diameter: Dp,
    onClick: () -> Unit,
    label: String = connectActionText(phase),
) {
    MarkerRing(if (dragon) DragonRing else HomeRing, phase, animate, diameter, onClick, label) {
        val disc = diameter * 0.84f
        Box(
            Modifier
                .size(disc)
                .background(if (dragon) DragonDisc else MarkDisc, CircleShape)
                .then(if (dragon) Modifier.border(1.dp, DragonRim, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(if (dragon) R.drawable.ic_wireguard_dragon else R.drawable.hardvpn_mark),
                contentDescription = null,
                modifier = Modifier.size(disc * 0.68f),
            )
        }
    }
}

/** How far the single ripple travels when a connection comes up, in ring radii. */
private const val RIPPLE_REACH = 0.9f

/** Where the light around a glowing ring has faded out, in ring radii. */
private const val GLOW_REACH = 1.5f

@Composable
private fun MarkerRing(
    tint: RingTint,
    phase: ConnectionPhase,
    animate: Boolean,
    diameter: Dp,
    onClick: () -> Unit,
    label: String = connectActionText(phase),
    content: @Composable () -> Unit,
) {
    val accent = if (phase == ConnectionPhase.Connected) tint.connected else tint.idle
    // One ripple confirms a new connection; opening the page on a running one stays still.
    val ripple = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        val cameUp = phase == ConnectionPhase.Connected && previous != ConnectionPhase.Connected
        previous = phase
        if (cameUp && animate) {
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(1_100, easing = LinearOutSlowInEasing))
        }
    }
    val status = connectionStatusText(phase)
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale = animateFloatAsState(if (pressed) 0.95f else 1f, tween(120), label = "markerPress")
    Box(
        modifier = Modifier
            .size(diameter)
            .graphicsLayer {
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .drawWithCache {
                val radius = size.minDimension / 2f
                val glowRadius = radius * GLOW_REACH
                val glow = if (!tint.glow) null else Brush.radialGradient(
                    1f / GLOW_REACH to accent.copy(alpha = 0.38f),
                    (1f + 1f / GLOW_REACH) / 2f to accent.copy(alpha = 0.11f),
                    1f to accent.copy(alpha = 0f),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = glowRadius,
                )
                onDrawBehind {
                    val wave = ripple.value
                    if (wave < 1f) {
                        drawCircle(accent, radius * (1f + RIPPLE_REACH * wave), alpha = 0.45f * (1f - wave), style = Stroke(2.dp.toPx()))
                    }
                    if (glow != null) drawCircle(glow, glowRadius) else drawCircle(accent, radius * 1.26f, alpha = 0.09f)
                    if (tint.shade > 0f) drawCircle(Color.Black, radius, alpha = tint.shade)
                    drawCircle(accent, radius, alpha = 0.15f)
                    drawCircle(accent, radius, alpha = tint.line, style = Stroke(tint.lineWidth.toPx()))
                    if (focused) drawCircle(Color.White, radius, style = Stroke(3.dp.toPx()))
                }
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = label
                stateDescription = status
            },
        contentAlignment = Alignment.Center,
    ) {
        if (phase == ConnectionPhase.Connecting) {
            ConnectingArc(color = Color.White, rotating = animate, modifier = Modifier.fillMaxSize())
        }
        content()
    }
}

/** Name plate under a marker. */
@Composable
fun MarkerLabel(text: String, theme: MapTheme) {
    Text(
        text = text,
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .background(theme.sheet.copy(alpha = 0.88f), RoundedCornerShape(14.dp))
            .border(1.dp, theme.action.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 5.dp),
        color = Color.White,
        fontSize = 15.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Logo at the start and one action at the end; shared by the map pages. */
@Composable
fun BrandHeader(accent: Color, action: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.hardvpn_mark),
            contentDescription = null,
            modifier = Modifier.size(width = 46.dp, height = 36.dp),
        )
        BrandName(accent, Modifier.weight(1f))
        action()
    }
}
