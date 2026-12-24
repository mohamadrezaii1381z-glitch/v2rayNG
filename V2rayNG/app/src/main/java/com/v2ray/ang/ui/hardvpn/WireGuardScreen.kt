package com.v2ray.ang.ui.hardvpn

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

private val WgCard = Color(0xFF0F0A22)
private val WgCardSelected = Color(0xFF241345)
private val WgControl = Color(0xFF1A1035)
private val WgViolet = Color(0xFF8B35FF)
private val WgLavender = Color(0xFFD7A6FF)
private val WgAccent = Color(0xFFB44CFF)

/** Violet light behind the control. It covers the whole page, so the status bar has no edge. */
private val WgBackdrop = Modifier.drawWithCache {
    val brush = Brush.radialGradient(
        listOf(WgViolet.copy(alpha = 0.18f), WgViolet.copy(alpha = 0f)),
        center = Offset(size.width / 2f, 250.dp.toPx()),
        radius = 400.dp.toPx(),
    )
    onDrawBehind { drawRect(brush) }
}
private val WgPalette = ConnectPalette(
    ringStart = WgViolet,
    ringEnd = Color(0xFFE2B5FF),
    headline = Color(0xFFE7CFFF),
    disc = Brush.linearGradient(listOf(Color(0xFF2A1457), Color(0xFF10082A))),
    connectedDisc = Brush.linearGradient(listOf(Color(0xFF123A3F), Color(0xFF10082A))),
    headlineSize = 20.sp,
    detailSize = 13.sp,
)

/** Presentation only. All connection state and actions belong to the existing owner. */
@Composable
fun WireGuardScreen(
    state: HardVpnUiState,
    onImport: (name: String, configText: String) -> Unit,
    onConnect: (profileId: String) -> Unit,
    onDisconnect: () -> Unit,
    onCancelConnection: () -> Unit,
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
        title = { Text(stringResource(R.string.wg_ui_paste), color = Color.White) },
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

    HardVpnPage(
        backdrop = WgBackdrop,
        bottomBar = {
            HardVpnBottomNavigation(
                selected = HardVpnDestination.WireGuard,
                compact = false,
                onSelect = onDestination,
            )
        },
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val stageSize = minOf(maxHeight - 340.dp, maxWidth - 64.dp).coerceIn(148.dp, 216.dp)
            val canImport = !state.wireGuard.importing && !pendingImport
            val displayed = remember(profiles, alphabetical) {
                if (alphabetical) profiles.sortedBy { it.name.lowercase() } else profiles
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "header") {
                    ScreenHeader(
                        title = stringResource(R.string.hv_nav_wireguard),
                        subtitle = stringResource(R.string.hv_wireguard_subtitle),
                        action = {
                            HeaderIconButton(
                                icon = AppIcon.Paste,
                                label = stringResource(R.string.wg_ui_paste),
                                enabled = canImport,
                                onClick = { showPaste = true },
                            )
                            HeaderIconButton(
                                icon = AppIcon.Plus,
                                label = stringResource(R.string.wg_ui_add),
                                enabled = canImport,
                                onClick = {
                                    try {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clip = clipboard.primaryClip
                                        // Text only: do not coerce clipboard URIs or fetch external content.
                                        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                                        if (text.isNullOrBlank()) notify(R.string.wg_ui_clipboard_empty) else importText(text)
                                    } catch (_: Exception) {
                                        notify(R.string.wg_ui_clipboard_unavailable)
                                    }
                                },
                            )
                        },
                    )
                }
                item(key = "connect") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ConnectionStatus(
                            phase = state.phase,
                            sessionStartedAt = state.sessionStartedAt,
                            message = state.statusMessage,
                            idleHint = stringResource(
                                if (target == null) R.string.wg_ui_empty else R.string.hv_hint_connect
                            ),
                            palette = WgPalette,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                        ConnectButton(
                            phase = state.phase,
                            palette = WgPalette,
                            stageSize = stageSize,
                            enabled = busy || state.isConnected || target != null,
                            animate = isResumed,
                            modifier = Modifier.padding(vertical = 24.dp),
                            onClick = {
                                when (state.phase) {
                                    ConnectionPhase.Connecting -> onCancelConnection()
                                    ConnectionPhase.Connected -> onDisconnect()
                                    ConnectionPhase.Disconnecting -> Unit
                                    ConnectionPhase.Disconnected, ConnectionPhase.Error ->
                                        target?.let { onConnect(it.id) }
                                }
                            },
                        ) {
                            // Original transparent artwork: no tint, crop or rotation.
                            Image(
                                painter = painterResource(R.drawable.ic_wireguard_dragon),
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(stageSize * 0.50f),
                            )
                        }
                    }
                }
                item(key = "profiles-heading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.hv_profiles),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            color = Color.White,
                            fontSize = 16.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (profiles.size > 1) {
                            SortChip(checked = alphabetical, onToggle = { alphabetical = it })
                        }
                    }
                }
                items(displayed, key = { it.id }, contentType = { "profile" }) { profile ->
                    val active = state.wireGuard.activeProfileId == profile.id
                    WgRow(
                        icon = AppIcon.Shield,
                        title = profile.name,
                        highlighted = active,
                        enabled = !busy,
                        onClick = {
                            if (active && state.isConnected) onDisconnect() else onConnect(profile.id)
                        },
                    ) {
                        if (active) {
                            DrawIcon(AppIcon.Check, WgLavender, Modifier.size(20.dp), strokeWidth = 2.2f)
                        }
                        HeaderIconButton(
                            icon = AppIcon.Trash,
                            label = stringResource(R.string.hv_source_remove, profile.name),
                            enabled = !busy && !(active && state.isConnected),
                            tint = Muted,
                            container = Color.Transparent,
                            onClick = { deleteTarget = profile },
                        )
                    }
                }
                item(key = "dedicated") {
                    WgRow(
                        icon = AppIcon.Layers,
                        title = stringResource(R.string.wg_ui_dedicated),
                        highlighted = false,
                        enabled = true,
                        onClick = { onDedicatedServer?.invoke() ?: notify(R.string.wg_ui_coming_soon) },
                    ) {
                        if (onDedicatedServer == null) {
                            Text(
                                text = stringResource(R.string.hv_coming_soon),
                                modifier = Modifier.padding(end = 12.dp),
                                color = Muted,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortChip(checked: Boolean, onToggle: (Boolean) -> Unit) {
    val label = stringResource(R.string.wg_ui_sort)
    val color = if (checked) Color.White else WgLavender
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onToggle)
            .semantics { contentDescription = label }
            .pill(if (checked) Color(0xFF3A1D6B) else WgControl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DrawIcon(AppIcon.Sort, color, Modifier.size(15.dp))
        Text(
            text = stringResource(R.string.hv_sort),
            modifier = Modifier.clearAndSetSemantics {},
            color = color,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            maxLines = 1,
        )
    }
}

/** Profile row. The main area and the trailing control are separate actions. */
@Composable
private fun WgRow(
    icon: AppIcon,
    title: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val shape = remember { RoundedCornerShape(16.dp) }
    Row(
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(if (highlighted) WgCardSelected else WgCard)
            .border(1.dp, if (highlighted) WgAccent.copy(alpha = 0.6f) else Hairline, shape)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .selectable(
                    selected = highlighted,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
                .heightIn(min = 62.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(WgAccent.copy(alpha = 0.13f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                DrawIcon(icon, WgLavender, Modifier.size(19.dp))
            }
            Column(modifier = Modifier.weight(1f).padding(start = 13.dp)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}
