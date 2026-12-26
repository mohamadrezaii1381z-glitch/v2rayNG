package com.v2ray.ang.ui.hardvpn

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

private val WgCard = Color(0xFF0F0A22)
private val WgControl = Color(0xFF1A1035)
private val WgLavender = Color(0xFFD7A6FF)

/** Outline of the profile that the connect button uses. */
private val WgSelected = Color(0x59B768FF)

private val WgAction = Brush.horizontalGradient(listOf(Color(0xFFB04CFF), Color(0xFF6A1FE0)))
private val DragonDiameter = 164.dp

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
    // Between two tunnels no profile is active; the chosen one must stay on its card meanwhile.
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    val targetId = state.wireGuard.activeProfileId ?: chosenId
        ?: state.recents.firstOrNull { it.kind == RecentKind.WireGuard }?.id
    val target = profiles.firstOrNull { it.id == targetId } ?: profiles.firstOrNull()
    fun connectTo(profileId: String) {
        chosenId = profileId
        onConnect(profileId)
    }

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

    val canImport = !state.wireGuard.importing && !pendingImport
    fun importFromClipboard() {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip
            // Text only: do not coerce clipboard URIs or fetch external content.
            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
            if (text.isNullOrBlank()) notify(R.string.wg_ui_clipboard_empty) else importText(text)
        } catch (_: Exception) {
            notify(R.string.wg_ui_clipboard_unavailable)
        }
    }
    // The current profile has its own card, so the list only holds the others.
    val others = remember(profiles, target?.id, alphabetical) {
        profiles.filter { it.id != target?.id }
            .let { list -> if (alphabetical) list.sortedBy { it.name.lowercase() } else list }
    }

    // A connection owned by another engine is not this profile's; connecting stops it first.
    val ownsTunnel = state.wireGuard.activeProfileId != null
    val phase = if (state.isConnected && !ownsTunnel) ConnectionPhase.Disconnected else state.phase

    // Without a profile the main action is to add one.
    val offersImport = target == null && phase != ConnectionPhase.Connected && !busy
    fun mainAction() {
        when {
            offersImport -> if (canImport) importFromClipboard()
            phase == ConnectionPhase.Connecting -> onCancelConnection()
            phase == ConnectionPhase.Connected -> onDisconnect()
            else -> target?.let { connectTo(it.id) }
        }
    }

    MapPage(
        theme = WireGuardMapTheme,
        countryCode = null,
        connected = phase == ConnectionPhase.Connected,
        destination = HardVpnDestination.WireGuard,
        onDestination = onDestination,
        header = {
            BrandHeader(WgLavender) {
                HeaderIconButton(
                    icon = AppIcon.Paste,
                    label = stringResource(R.string.wg_ui_paste),
                    enabled = canImport,
                    tint = WgLavender,
                    container = Color(0x24FFFFFF),
                    onClick = { showPaste = true },
                )
            }
        },
        markerDiameter = DragonDiameter,
        marker = { diameter ->
            EmblemMarker(
                dragon = true,
                phase = phase,
                animate = isResumed,
                diameter = diameter,
                onClick = ::mainAction,
                label = if (offersImport) stringResource(R.string.wg_ui_import) else connectActionText(phase),
            )
        },
        captionHeight = 24.dp,
        caption = {},
    ) {
        ConnectionStatus(phase, state.sessionStartedAt, state.statusMessage.takeIf { phase == state.phase })
        Spacer(Modifier.height(8.dp))
        if (target != null) {
            ProfileCard(
                name = target.name,
                onDelete = { deleteTarget = target }.takeIf { !busy && phase != ConnectionPhase.Connected },
            )
        } else {
            Text(
                text = stringResource(R.string.wg_ui_empty),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SheetCard, CardShape)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                color = Muted,
                fontSize = 14.sp,
                lineHeight = 22.sp,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (offersImport) {
            PrimaryButton(
                text = stringResource(R.string.wg_ui_import),
                onClick = ::mainAction,
                modifier = Modifier.fillMaxWidth().heightIn(min = 66.dp),
                enabled = canImport,
                fill = WgAction,
            )
        } else {
            ConnectAction(
                phase = phase,
                fill = WgAction,
                onClick = ::mainAction,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.hv_my_profiles),
                modifier = Modifier.semantics { heading() },
                color = Color(0xFFCDB6F2),
                fontSize = 15.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (others.size > 1) SortChip(checked = alphabetical, onToggle = { alphabetical = it })
                val add = stringResource(R.string.wg_ui_add)
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = canImport, role = Role.Button, onClick = ::importFromClipboard)
                        .semantics { contentDescription = add }
                        .heightIn(min = 48.dp)
                        .padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DrawIcon(AppIcon.Plus, WgLavender, Modifier.size(18.dp), strokeWidth = 2.4f)
                    Text(
                        text = stringResource(R.string.hv_action_add),
                        modifier = Modifier.clearAndSetSemantics {},
                        color = WgLavender,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
        others.forEach { profile ->
            key(profile.id) {
                WgRow(title = profile.name, enabled = true, onClick = { connectTo(profile.id) }) {
                    RowTag(stringResource(R.string.hv_action_connect), WgLavender, Modifier.clearAndSetSemantics {})
                    DeleteButton(profile.name, enabled = !busy) { deleteTarget = profile }
                }
            }
        }
        WgRow(
            title = stringResource(R.string.wg_ui_dedicated),
            icon = AppIcon.Layers,
            enabled = true,
            onClick = { onDedicatedServer?.invoke() ?: notify(R.string.wg_ui_coming_soon) },
        ) {
            if (onDedicatedServer == null) {
                RowTag(stringResource(R.string.hv_coming_soon), Muted, Modifier.padding(end = 10.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** The profile in use or used next. Deleting is offered only while no tunnel is running. */
@Composable
private fun ProfileCard(name: String, onDelete: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SheetCard, CardShape)
            .border(1.dp, WgSelected, CardShape)
            .heightIn(min = 70.dp)
            .padding(start = 14.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WireGuardBadge(44.dp)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 13.dp)) {
            Text(
                text = name,
                color = Color.White,
                fontSize = 17.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.hv_wireguard_profile),
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onDelete != null) DeleteButton(name, enabled = true, onDelete)
    }
}

@Composable
private fun DeleteButton(name: String, enabled: Boolean, onClick: () -> Unit) {
    HeaderIconButton(
        icon = AppIcon.Trash,
        label = stringResource(R.string.hv_source_remove, name),
        enabled = enabled,
        tint = Muted,
        container = Color.Transparent,
        onClick = onClick,
    )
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

/** Small label at the end of a row. The row itself carries the action. */
@Composable
private fun RowTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .background(color.copy(alpha = 0.13f), CircleShape)
            .padding(horizontal = 13.dp, vertical = 4.dp),
        color = color,
        fontSize = 13.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
    )
}

/** Profile row. The main area and the trailing delete control are separate actions. */
@Composable
private fun WgRow(
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: AppIcon? = null,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .clip(CardShape)
            .background(SheetCard)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .heightIn(min = 62.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon == null) {
                WireGuardBadge(38.dp)
            } else {
                Box(
                    modifier = Modifier.size(38.dp).background(Color(0xFF3A1A70), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    DrawIcon(icon, Color(0xFFD7A8FF), Modifier.size(20.dp))
                }
            }
            Text(
                text = title,
                modifier = Modifier.weight(1f).padding(horizontal = 13.dp),
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}
