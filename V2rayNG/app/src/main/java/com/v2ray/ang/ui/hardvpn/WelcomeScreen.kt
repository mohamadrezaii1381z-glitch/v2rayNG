package com.v2ray.ang.ui.hardvpn

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

private class TermsSection(@StringRes val title: Int, @StringRes val body: Int)

private val TERMS = listOf(
    TermsSection(R.string.hv_terms_service_title, R.string.hv_terms_service_body),
    TermsSection(R.string.hv_terms_use_title, R.string.hv_terms_use_body),
    TermsSection(R.string.hv_terms_liability_title, R.string.hv_terms_liability_body),
    TermsSection(R.string.hv_terms_license_title, R.string.hv_terms_license_body),
    TermsSection(R.string.hv_terms_changes_title, R.string.hv_terms_changes_body),
)

private val VPN_DATA = listOf(
    TermsSection(R.string.hv_vpn_data_use_title, R.string.hv_vpn_data_use_body),
    TermsSection(R.string.hv_vpn_data_direct_title, R.string.hv_vpn_data_direct_body),
    TermsSection(R.string.hv_vpn_data_seen_title, R.string.hv_vpn_data_seen_body),
    TermsSection(R.string.hv_vpn_data_public_title, R.string.hv_vpn_data_public_body),
)

/**
 * First-launch form, shown once per terms version: the terms, then the VPN data notice.
 *
 * The notice is a page of its own with its own checkbox because Google Play does not accept a
 * VpnService disclosure that only appears inside the terms or together with other disclosures.
 */
@Composable
fun WelcomeScreen(onAccept: () -> Unit, onExit: () -> Unit) {
    var onVpnData by rememberSaveable { mutableStateOf(false) }
    var termsChecked by rememberSaveable { mutableStateOf(false) }
    var vpnDataChecked by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = onVpnData) { onVpnData = false }

    // Keyed, so that the second page starts at its top.
    key(onVpnData) {
        if (onVpnData) {
            WelcomePage(
                step = 2,
                title = stringResource(R.string.hv_vpn_data_title),
                sections = VPN_DATA,
                consent = stringResource(R.string.hv_vpn_data_accept),
                checked = vpnDataChecked,
                onCheckedChange = { vpnDataChecked = it },
                confirmLabel = stringResource(R.string.hv_welcome_start),
                onConfirm = onAccept,
                dismissLabel = stringResource(R.string.hv_action_back),
                onDismiss = { onVpnData = false },
            )
        } else {
            WelcomePage(
                step = 1,
                title = stringResource(R.string.hv_terms_title),
                sections = TERMS,
                consent = stringResource(R.string.hv_terms_accept),
                checked = termsChecked,
                onCheckedChange = { termsChecked = it },
                confirmLabel = stringResource(R.string.hv_welcome_continue),
                onConfirm = { onVpnData = true },
                dismissLabel = stringResource(R.string.hv_welcome_exit),
                onDismiss = onExit,
            )
        }
    }
}

@Composable
private fun WelcomePage(
    step: Int,
    title: String,
    sections: List<TermsSection>,
    consent: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    dismissLabel: String,
    onDismiss: () -> Unit,
) {
    HardVpnPage(
        bottomBar = {
            // Pinned, so that nobody has to scroll to find out how to go on.
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HardVpnCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(text = consent, color = Color.White, fontSize = 16.sp, lineHeight = 25.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryButton(text = dismissLabel, onClick = onDismiss, outlined = true)
                    PrimaryButton(
                        text = confirmLabel,
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f),
                        enabled = checked,
                    )
                }
            }
        },
    ) {
        ScreenHeader(title = title, subtitle = stringResource(R.string.hv_welcome_step, step, 2))
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            sections.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionLabel(text = stringResource(section.title))
                    Text(
                        text = stringResource(section.body),
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 26.sp,
                    )
                }
            }
        }
    }
}
