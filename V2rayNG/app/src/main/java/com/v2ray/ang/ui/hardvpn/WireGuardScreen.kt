package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * WireGuard section: manual import of AmneziaWG/WireGuard configurations and a real
 * connection through the genuine AmneziaWG engine.
 *
 * Only profile names and structural metadata are rendered; configuration contents
 * (private keys, endpoints) never enter UI state. Connection state is the shared,
 * engine-reported [ConnectionPhase] — Connected appears only after the AmneziaWG
 * backend reports the tunnel UP. Automatic WARP profile generation is intentionally
 * not part of this screen yet.
 */
@Composable
fun WireGuardScreen(
    state: HardVpnUiState,
    onImport: (name: String, configText: String) -> Unit,
    onConnect: (profileId: String) -> Unit,
    onDisconnect: () -> Unit,
    onDeleteProfile: (String) -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
) {
    var profileName by rememberSaveable { mutableStateOf("") }
    // Private keys must not enter saved-instance state. Keep failed imports editable.
    var configText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<WgProfileUi?>(null) }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = "Delete WireGuard profile",
            message = "\"${target.name}\" and its stored configuration will be removed from this device.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                onDeleteProfile(target.id)
            },
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Navy) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
        ) {
            ScreenHeader(
                title = "WireGuard",
                subtitle = "AmneziaWG engine · manual configuration import",
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spacer(Modifier.height(2.dp))

                // ---- Manual import -------------------------------------------------
                HardVpnCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Import AmneziaWG / WireGuard config",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Paste a .conf configuration (wg-quick format, including " +
                                "AmneziaWG parameters when present). It is validated by the " +
                                "AmneziaWG engine before it is saved.",
                            color = Muted,
                            fontSize = 10.sp,
                        )
                        HardVpnTextField(
                            value = profileName,
                            onValueChange = { profileName = it },
                            placeholder = "Profile name",
                            contentDescription = "WireGuard profile name",
                        )
                        HardVpnTextField(
                            value = configText,
                            onValueChange = { configText = it },
                            placeholder = "[Interface] … [Peer] …",
                            singleLine = false,
                            minHeight = 120.dp,
                            keyboardType = KeyboardType.Text,
                            contentDescription = "WireGuard configuration text",
                        )
                        PrimaryButton(
                            text = if (state.wireGuard.importing) "Validating…" else "Import profile",
                            onClick = {
                                onImport(profileName, configText)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = configText.isNotBlank() && !state.wireGuard.importing,
                        )
                    }
                }

                // ---- Saved profiles ------------------------------------------------
                if (state.wireGuard.profiles.isEmpty()) {
                    EmptyState(
                        icon = AppIcon.Shield,
                        title = "No WireGuard profiles yet",
                        body = "Import an AmneziaWG or WireGuard configuration above to connect.",
                    )
                } else {
                    state.wireGuard.profiles.forEach { profile ->
                        val isActive = state.wireGuard.activeProfileId == profile.id
                        HardVpnCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Text(
                                    text = profile.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = buildString {
                                        append(if (profile.isAmnezia) "AmneziaWG" else "WireGuard")
                                        append(" · ")
                                        append(profile.peerCount)
                                        append(if (profile.peerCount == 1) " peer" else " peers")
                                        if (isActive) append(" · active")
                                    },
                                    color = Muted,
                                    fontSize = 10.sp,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    PrimaryButton(
                                        text = when {
                                            isActive && state.isConnected -> "Disconnect"
                                            isActive && state.phase == ConnectionPhase.Connecting -> "Connecting…"
                                            else -> "Connect"
                                        },
                                        onClick = {
                                            if (isActive && state.isConnected) onDisconnect()
                                            else onConnect(profile.id)
                                        },
                                        modifier = Modifier.weight(1f),
                                        enabled = !(isActive && state.phase == ConnectionPhase.Connecting) &&
                                            state.phase != ConnectionPhase.Disconnecting,
                                    )
                                    PrimaryButton(
                                        text = "Delete",
                                        onClick = { deleteTarget = profile },
                                        modifier = Modifier.weight(1f),
                                        outlined = true,
                                        destructive = true,
                                        enabled = !(isActive && state.isConnected),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            HardVpnBottomNavigation(
                selected = HardVpnDestination.WireGuard,
                compact = false,
                onSelect = onDestination,
            )
        }
    }
}
