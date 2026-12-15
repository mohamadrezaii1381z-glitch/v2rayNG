package com.v2ray.ang.ui.hardvpn

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

private val WgBackground = Color(0xFF07040F)
private val WgCard = Color(0xFF120D23)
private val WgViolet = Color(0xFF8B35FF)
private val WgNeon = Color(0xFFB44CFF)
private val WgText = Color(0xFFF5F0FF)
private val WgMuted = Color(0xFFA99BBE)
private val WgAmbient = Brush.radialGradient(listOf(WgViolet.copy(alpha = 0.17f), Color.Transparent), radius = 900f)
private val WgHalo = Brush.radialGradient(listOf(WgViolet.copy(alpha = 0.24f), Color.Transparent))
private val WgInner = Brush.verticalGradient(listOf(Color(0xFF190D32), WgBackground))
private val WgList = Brush.verticalGradient(listOf(WgCard, WgBackground))

/** Presentation only. All connection state and actions belong to the existing owner. */
@Composable
fun WireGuardScreen(
    state: HardVpnUiState,
    onImport: (name: String, configText: String) -> Unit,
    onConnect: (profileId: String) -> Unit,
    onDisconnect: () -> Unit,
    onDeleteProfile: (String) -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
    isResumed: Boolean = true,
    onDedicatedServer: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<WgProfileUi?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var pastedText by remember { mutableStateOf("") } // Never saved to instance state.
    var alphabetical by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf(false) }
    var profilesBeforeImport by remember { mutableStateOf(emptySet<String>()) }
    val defaultName = stringResource(R.string.wg_ui_profile_name)
    val profiles = state.wireGuard.profiles
    val busy = state.phase == ConnectionPhase.Connecting || state.phase == ConnectionPhase.Disconnecting
    val target = profiles.firstOrNull { it.id == state.wireGuard.activeProfileId } ?: profiles.firstOrNull()

    fun notify(message: Int) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun importText(text: String) {
        if (state.wireGuard.importing || pendingImport) return
        if (text.isBlank()) {
            notify(R.string.wg_ui_clipboard_empty)
            return
        }
        profilesBeforeImport = profiles.map { it.id }.toSet()
        pendingImport = true
        onImport(defaultName, text) // Existing official parser, validation and encrypted store.
    }
    LaunchedEffect(pendingImport, state.wireGuard.importing, profiles) {
        if (!pendingImport || state.wireGuard.importing) return@LaunchedEffect
        val saved = profiles.any { it.id !in profilesBeforeImport }
        notify(if (saved) R.string.wg_ui_import_success else R.string.wg_ui_import_failure)
        if (saved) {
            pastedText = ""
            showPaste = false
        }
        pendingImport = false
    }

    deleteTarget?.let { profile ->
        ConfirmDialog(
            title = stringResource(R.string.wg_ui_delete),
            message = stringResource(R.string.wg_ui_delete_message, profile.name),
            confirmLabel = stringResource(R.string.wg_ui_delete),
            destructive = true,
            onDismiss = { deleteTarget = null },
            onConfirm = { deleteTarget = null; onDeleteProfile(profile.id) },
        )
    }
    // Retains the existing manual-paste capability without a profile-naming workflow.
    if (showPaste) AlertDialog(
        onDismissRequest = { if (!state.wireGuard.importing) showPaste = false },
        containerColor = WgCard,
        title = { Text(stringResource(R.string.wg_ui_paste), color = WgText) },
        text = {
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                HardVpnTextField(
                    value = pastedText, onValueChange = { pastedText = it },
                    placeholder = stringResource(R.string.wg_ui_config_hint),
                    contentDescription = stringResource(R.string.wg_ui_paste),
                    singleLine = false, minHeight = 160.dp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { importText(pastedText) },
                enabled = pastedText.isNotBlank() && !state.wireGuard.importing && !pendingImport) {
                Text(stringResource(R.string.wg_ui_import))
            }
        },
        dismissButton = {
            TextButton(onClick = { showPaste = false }, enabled = !state.wireGuard.importing) {
                Text(stringResource(R.string.wg_ui_close))
            }
        },
    )

    Surface(Modifier.fillMaxSize(), color = WgBackground) {
        Box(Modifier.fillMaxSize().background(WgAmbient)) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                // Capture before nested layout scopes hide the constraints receiver.
                val availableHeight = maxHeight
                val circleSize = minOf(maxWidth - 48.dp, availableHeight * 0.43f, 340.dp).coerceAtLeast(120.dp)
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        WgIconButton(stringResource(R.string.wg_ui_add), enabled = !state.wireGuard.importing && !pendingImport,
                            onClick = {
                                try {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = clipboard.primaryClip
                                    // Text only: do not coerce clipboard URIs or fetch external content.
                                    val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                                    if (text.isNullOrBlank()) notify(R.string.wg_ui_clipboard_empty) else importText(text)
                                } catch (_: Exception) { notify(R.string.wg_ui_clipboard_unavailable) }
                            }) { DrawIcon(AppIcon.Plus, WgText, Modifier.size(26.dp)) }
                        Spacer(Modifier.weight(1f))
                        Surface(
                            onClick = { onDedicatedServer?.invoke() ?: notify(R.string.wg_ui_coming_soon) },
                            shape = RoundedCornerShape(50), color = WgCard,
                            border = androidx.compose.foundation.BorderStroke(1.dp, WgViolet.copy(alpha = 0.7f)),
                            modifier = Modifier.weight(4f).heightIn(min = 52.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WgServerIcon(Modifier.size(23.dp))
                                Text(stringResource(R.string.wg_ui_dedicated), Modifier.weight(1f),
                                    color = WgText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                WgChevron()
                            }
                        }
                    }
                    val status = stringResource(when (state.phase) {
                        ConnectionPhase.Disconnected -> R.string.wg_ui_disconnected
                        ConnectionPhase.Connecting -> R.string.wg_ui_connecting
                        ConnectionPhase.Connected -> R.string.wg_ui_connected
                        ConnectionPhase.Disconnecting -> R.string.wg_ui_disconnecting
                        ConnectionPhase.Error -> R.string.wg_ui_error
                    })
                    Box(Modifier.padding(vertical = 10.dp).size(circleSize)
                        .background(WgHalo, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxSize(0.89f).clip(CircleShape)
                            .background(WgInner)
                            .border(4.dp, WgViolet.copy(alpha = 0.8f), CircleShape)
                            .clickable(enabled = !busy && (state.isConnected || target != null), role = Role.Button,
                                onClickLabel = status,
                                onClick = { if (state.isConnected) onDisconnect() else target?.let { onConnect(it.id) } })
                            .semantics { contentDescription = status }, contentAlignment = Alignment.Center) {
                            // Original transparent artwork: no tint, crop, rotation or
                            // state-dependent visibility. Only the sibling ring rotates.
                            Image(
                                painter = painterResource(R.drawable.ic_wireguard_dragon),
                                contentDescription = null, // The parent announces VPN status.
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.align(Alignment.Center).size(circleSize * 0.50f),
                            )
                            Text(status, color = if (state.isConnected) HardGreen else WgText,
                                fontSize = if (circleSize < 220.dp) 14.sp else 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .padding(start = 16.dp, end = 16.dp, bottom = circleSize * 0.07f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)

                        }
                        ConnectionRing(
                            green = state.isConnected,
                            rotating = isResumed && state.phase == ConnectionPhase.Connecting,
                            settled = state.phase != ConnectionPhase.Connecting,
                            modifier = Modifier.fillMaxSize(), idleColor = WgNeon,
                            idleTipColor = Color(0xFFEBCBFF),
                        )
                    }
                    Column(
                        Modifier.height(maxOf(240.dp, availableHeight - circleSize - 180.dp))
                            .widthIn(max = 560.dp).fillMaxWidth()
                            .padding(horizontal = 16.dp).clip(RoundedCornerShape(30.dp))
                            .background(WgList)
                            .border(1.dp, WgViolet.copy(alpha = 0.3f), RoundedCornerShape(30.dp))
                            .padding(horizontal = 12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            WgServerIcon(Modifier.padding(start = 6.dp).size(25.dp))
                            Text(stringResource(R.string.wg_ui_servers), Modifier.weight(1f).padding(horizontal = 10.dp),
                                color = WgText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            WgIconButton(stringResource(R.string.wg_ui_sort), onClick = { alphabetical = !alphabetical }) {
                                Canvas(Modifier.size(22.dp)) {
                                    repeat(3) { row ->
                                        drawLine(WgMuted, Offset(0f, size.height * (0.2f + row * 0.3f)),
                                            Offset(size.width * (1f - row * 0.25f), size.height * (0.2f + row * 0.3f)),
                                            strokeWidth = 2.dp.toPx())
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { showPaste = true }, enabled = !state.wireGuard.importing) {
                            Text(stringResource(R.string.wg_ui_paste), color = WgMuted, fontSize = 12.sp)
                        }
                        val displayed = remember(profiles, alphabetical) {
                            if (alphabetical) profiles.sortedBy { it.name.lowercase() } else profiles
                        }
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 16.dp)) {
                            if (displayed.isEmpty()) item {
                                Text(stringResource(R.string.wg_ui_empty), color = WgMuted,
                                    modifier = Modifier.padding(16.dp), fontSize = 14.sp)
                            }
                            items(displayed, key = { it.id }) { profile ->
                                val active = state.wireGuard.activeProfileId == profile.id
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                                    .background(WgBackground)
                                    .border(1.dp, if (active) WgViolet else WgViolet.copy(alpha = 0.18f), RoundedCornerShape(26.dp)),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f).heightIn(min = 58.dp)
                                        .clickable(enabled = !busy, role = Role.Button, onClick = {
                                            if (active && state.isConnected) onDisconnect() else onConnect(profile.id)
                                        }).padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(profile.name, Modifier.weight(1f), color = WgText, fontSize = 15.sp,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        // WgProfileUi has no latency projection. Never borrow an Xray ping.
                                        Text(stringResource(R.string.wg_ui_latency_unavailable), color = WgMuted, fontSize = 11.sp)
                                        WgChevron()
                                    }
                                    WgIconButton(stringResource(R.string.wg_ui_delete),
                                        enabled = !busy && !(active && state.isConnected),
                                        onClick = { deleteTarget = profile }) {
                                        DrawIcon(AppIcon.Trash, WgMuted, Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                    }
                    HardVpnBottomNavigation(selected = HardVpnDestination.WireGuard,
                        compact = availableHeight < 600.dp, onSelect = onDestination)
                }
            }
        }
    }
}

@Composable
private fun WgIconButton(label: String, enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(WgViolet.copy(alpha = 0.08f))
        .border(1.dp, WgViolet.copy(alpha = if (enabled) 0.5f else 0.15f), CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun WgChevron() {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    DrawIcon(AppIcon.Chevron, WgMuted, Modifier.size(17.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f })
}

@Composable
private fun WgServerIcon(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        repeat(3) { row ->
            val y = row * size.height / 3f
            drawRoundRect(WgNeon, Offset(0f, y), Size(size.width, size.height * 0.25f), CornerRadius(3.dp.toPx()))
            drawCircle(WgBackground, size.width * 0.045f, Offset(size.width * 0.16f, y + size.height * 0.125f))
        }
    }
}
