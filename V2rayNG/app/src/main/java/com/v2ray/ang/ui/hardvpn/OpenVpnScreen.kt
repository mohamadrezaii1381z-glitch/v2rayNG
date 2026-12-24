package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import java.util.Locale

/** Safe OpenVPN row: no address, port, protocol or publisher-measured ping. */
data class OpenVpnServerRow(
    val id: String,
    val name: String,
    val countryCode: String?,
    val sourceName: String,
)

private class LabelledServer(val row: OpenVpnServerRow, val label: String, val searchIndex: String)

/**
 * OpenVPN section. Stateless: the engine and the daily list belong to their own owner, and
 * this screen is not reachable until that owner is wired into the navigation.
 *
 * @param isActive the running or connecting tunnel belongs to OpenVPN
 * @param lastUpdatedAt wall-clock time of the last successful download, 0 when there is none
 * @param refreshFailed the last download failed and [servers] is the previous list
 */
@Composable
fun OpenVpnScreen(
    servers: List<OpenVpnServerRow>,
    selectedId: String?,
    phase: ConnectionPhase,
    isActive: Boolean,
    lastUpdatedAt: Long,
    loading: Boolean,
    refreshing: Boolean,
    refreshFailed: Boolean,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onConnectToggle: () -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
    destination: HardVpnDestination,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val queryKey = remember(query) { searchKey(query.trim()) }
    val fallbackName = stringResource(R.string.hv_server_unknown)
    val locale = LocalConfiguration.current.locales[0]
    val labelled = remember(servers, fallbackName, locale) {
        servers.map { row ->
            val country = row.countryCode?.let { Locale.forLanguageTag("und-$it").getDisplayCountry(locale) }.orEmpty()
            val label = row.name.ifBlank { country.ifBlank { fallbackName } }
            LabelledServer(row, label, searchKey("$label $country ${row.countryCode.orEmpty()}"))
        }
    }
    val visible = remember(labelled, queryKey) {
        if (queryKey.isEmpty()) labelled else labelled.filter { queryKey in it.searchIndex }
    }
    val selected = remember(labelled, selectedId) { labelled.firstOrNull { it.row.id == selectedId } }

    HardVpnPage(
        bottomBar = {
            if (servers.isNotEmpty()) {
                ConnectBar(
                    serverName = selected?.label,
                    countryCode = selected?.row?.countryCode,
                    phase = phase,
                    isActive = isActive,
                    onToggle = onConnectToggle,
                )
            }
            HardVpnBottomNavigation(selected = destination, compact = false, onSelect = onDestination)
        },
    ) {
        ScreenHeader(
            title = stringResource(R.string.hv_nav_openvpn),
            subtitle = stringResource(R.string.hv_openvpn_subtitle),
            action = {
                HeaderIconButton(
                    icon = AppIcon.Refresh,
                    label = stringResource(R.string.hv_action_refresh),
                    enabled = !refreshing,
                    onClick = onRefresh,
                )
            },
        )

        if (servers.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (loading || refreshing) {
                    EmptyState(
                        icon = AppIcon.Refresh,
                        title = stringResource(R.string.hv_loading_title),
                        body = stringResource(R.string.hv_loading_body),
                    )
                } else {
                    EmptyState(
                        icon = AppIcon.OpenVpn,
                        title = stringResource(R.string.hv_empty_title),
                        body = stringResource(R.string.hv_openvpn_empty_body),
                    )
                    PrimaryButton(
                        text = stringResource(R.string.hv_action_refresh),
                        onClick = onRefresh,
                    )
                }
            }
            return@HardVpnPage
        }

        SearchField(
            query = query,
            onQueryChange = { query = it },
            placeholder = stringResource(R.string.hv_search_hint),
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
        ) {
            item(key = "updated") {
                Text(
                    text = if (refreshFailed) {
                        stringResource(R.string.hv_openvpn_refresh_failed)
                    } else {
                        lastUpdatedLabel(lastUpdatedAt)
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    color = if (refreshFailed) Gold else Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
            if (visible.isEmpty()) {
                item(key = "no-results") {
                    EmptyState(
                        icon = AppIcon.Search,
                        title = stringResource(R.string.hv_empty_search_title),
                        body = stringResource(R.string.hv_empty_search_body),
                    )
                }
            }
            items(items = visible, key = { it.row.id }, contentType = { "server" }) { server ->
                ServerRow(
                    name = server.label,
                    countryCode = server.row.countryCode,
                    selected = server.row.id == selectedId,
                    onClick = { onSelect(server.row.id) },
                )
            }
        }
    }
}
