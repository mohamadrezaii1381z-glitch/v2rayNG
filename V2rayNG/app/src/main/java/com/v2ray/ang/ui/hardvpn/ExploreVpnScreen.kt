package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

/**
 * ExploreVPN: a completely independent configuration domain.
 *
 * It has its own sources, storage bucket, selection, search and refresh lifecycle. It never
 * reads the Home source index, and its rows are safe projections with no technical details.
 */
@Composable
fun ExploreVpnScreen(
    state: HardVpnUiState,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onPing: () -> Unit,
    onManageSources: () -> Unit,
    onAddSource: () -> Unit,
    onConnectToggle: () -> Unit,
    onDestination: (HardVpnDestination) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var sortByPing by rememberSaveable { mutableStateOf(true) }
    val servers = state.explore.servers
    val queryKey = remember(query) { searchKey(query.trim()) }
    val visible = remember(servers, queryKey, sortByPing) {
        val filtered = if (queryKey.isEmpty()) servers
        else servers.filter { it.searchIndex.contains(queryKey) }
        if (sortByPing) {
            // Best real ping first; unmeasured servers stay at the end, never invented.
            filtered.sortedWith(
                compareBy<SafeServer> { !(it.hasMeasuredPing) }
                    .thenBy { it.pingMs ?: Long.MAX_VALUE }
            )
        } else filtered
    }
    val selected = remember(servers, state.selectedExplore) {
        servers.firstOrNull { it.guid == state.selectedExplore }
    }

    HardVpnPage(
        backdrop = { MapStrip() },
        bottomBar = {
            if (servers.isNotEmpty()) {
                ConnectBar(
                    serverName = selected?.displayName,
                    countryCode = selected?.countryCode,
                    phase = state.phase,
                    isActive = state.activeDomain == ConfigDomain.Explore &&
                            !state.tracksInProcessTunnel,
                    onToggle = onConnectToggle,
                )
            }
            HardVpnBottomNavigation(
                selected = HardVpnDestination.ExploreVpn,
                compact = false,
                onSelect = onDestination,
            )
        },
    ) {
        ScreenHeader(
            title = stringResource(R.string.hv_nav_explore),
            subtitle = stringResource(R.string.hv_explore_subtitle),
            action = {
                HeaderIconButton(
                    icon = AppIcon.Refresh,
                    label = stringResource(R.string.hv_action_refresh),
                    enabled = !state.refreshing,
                    onClick = onRefresh,
                )
                HeaderIconButton(
                    icon = AppIcon.Gauge,
                    label = stringResource(R.string.hv_action_ping),
                    enabled = !state.pingRunning && servers.isNotEmpty(),
                    onClick = onPing,
                )
                HeaderIconButton(
                    icon = AppIcon.Layers,
                    label = stringResource(R.string.hv_action_sources),
                    onClick = onManageSources,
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
                if (state.exploreLoading || state.refreshing) {
                    EmptyState(
                        icon = AppIcon.Refresh,
                        title = stringResource(R.string.hv_loading_title),
                        body = stringResource(R.string.hv_loading_body),
                    )
                } else {
                    EmptyState(
                        icon = AppIcon.Globe,
                        title = stringResource(R.string.hv_empty_title),
                        body = stringResource(R.string.hv_empty_body),
                    )
                    PrimaryButton(
                        text = stringResource(R.string.hv_source_add),
                        onClick = onAddSource,
                    )
                }
            }
            return@HardVpnPage
        }

        ListSheet {
            SearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.hv_search_hint),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            // The count moves to its own line when long labels leave no room for it.
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(
                        text = stringResource(R.string.hv_sort_ping),
                        icon = AppIcon.Gauge,
                        selected = sortByPing,
                        onClick = { sortByPing = true },
                    )
                    ChoiceChip(
                        text = stringResource(R.string.hv_sort_default),
                        icon = null,
                        selected = !sortByPing,
                        onClick = { sortByPing = false },
                    )
                }
                Text(
                    text = stringResource(
                        if (queryKey.isEmpty()) R.string.hv_server_count else R.string.hv_search_results,
                        visible.size,
                    ),
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                )
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            ) {
                if (visible.isEmpty()) {
                    item(key = "explore-empty-search") {
                        EmptyState(
                            icon = AppIcon.Search,
                            title = stringResource(R.string.hv_empty_search_title),
                            body = stringResource(R.string.hv_empty_search_body),
                        )
                    }
                }
                items(items = visible, key = { it.guid }, contentType = { "server" }) { server ->
                    ServerRow(
                        name = server.displayName,
                        countryCode = server.countryCode,
                        selected = server.guid == state.selectedExplore,
                        onClick = { onSelect(server.guid) },
                        caption = stringResource(R.string.hv_public_server),
                    ) {
                        PingBadge(pingMs = server.pingMs, valueMinWidth = PingColumnWidth)
                    }
                }
            }
        }
    }
}
