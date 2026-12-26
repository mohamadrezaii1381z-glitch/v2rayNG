package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

/**
 * Server list for one domain (Home or ExploreVPN).
 *
 * Search is local to this screen, so the two domains keep independent search state. Rows only
 * ever receive [SafeServer] projections, which cannot expose addresses, ports or credentials.
 */
@Composable
fun ServerPickerScreen(
    domain: ConfigDomain,
    servers: List<SafeServer>,
    selectedGuid: String?,
    autoSelect: Boolean,
    loading: Boolean,
    refreshing: Boolean,
    ping: PingUiState,
    pingEnabled: Boolean,
    onSelect: (String) -> Unit,
    onSelectAuto: () -> Unit,
    onRefresh: () -> Unit,
    onPing: () -> Unit,
    onManageSources: () -> Unit,
    onAddSource: () -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable(domain) { mutableStateOf("") }
    val queryKey = remember(query) { searchKey(query.trim()) }
    val listState = rememberLazyListState()
    val touch = remember { ListTouch() }
    val sorted = rememberSettledOrder(
        latest = remember(servers) { sortedByPing(servers) { it.pingMs } },
        listState = listState,
        touch = touch,
        userRuns = ping.userRuns[domain] ?: 0,
        choice = null,
        id = { it.guid },
    )
    val visible = remember(sorted, queryKey) {
        if (queryKey.isEmpty()) sorted else sorted.filter { it.searchIndex.contains(queryKey) }
    }
    val fastest = remember(servers) {
        servers.filter { it.hasMeasuredPing }.minByOrNull { it.pingMs ?: Long.MAX_VALUE }
    }

    HardVpnPage {
        ScreenHeader(
            title = stringResource(
                if (domain == ConfigDomain.Home) R.string.hv_picker_title else R.string.hv_nav_explore
            ),
            subtitle = if (servers.isEmpty()) null else stringResource(
                R.string.hv_picker_summary,
                servers.size,
                remember(servers) { servers.count { it.hasMeasuredPing } },
            ),
            onBack = onBack,
            action = {
                HeaderIconButton(
                    icon = AppIcon.Refresh,
                    label = stringResource(R.string.hv_action_refresh),
                    enabled = !refreshing,
                    onClick = onRefresh,
                )
                HeaderIconButton(
                    icon = AppIcon.Layers,
                    label = stringResource(R.string.hv_action_sources),
                    onClick = onManageSources,
                )
            },
        )

        if (servers.isNotEmpty()) {
            SearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.hv_search_hint),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }

        Box(Modifier.weight(1f)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().watchTouch(touch),
                state = listState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = PingFabClearance),
            ) {
                if (queryKey.isEmpty() && domain == ConfigDomain.Home && servers.isNotEmpty()) {
                    item(key = "auto-select") {
                        SmartAutoSelectRow(
                            selected = autoSelect,
                            fastestLabel = fastest?.displayName?.takeIf { autoSelect },
                            onClick = onSelectAuto,
                        )
                    }
                }
                if (servers.isNotEmpty()) {
                    item(key = "heading") {
                        SectionLabel(
                            text = if (queryKey.isEmpty()) {
                                stringResource(R.string.hv_all_servers)
                            } else {
                                stringResource(R.string.hv_search_results, visible.size)
                            },
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                        )
                    }
                }

                when {
                    loading && servers.isEmpty() -> item(key = "loading") {
                        EmptyState(
                            icon = AppIcon.Refresh,
                            title = stringResource(R.string.hv_loading_title),
                            body = stringResource(R.string.hv_loading_body),
                        )
                    }

                    servers.isEmpty() -> item(key = "empty") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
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

                    visible.isEmpty() -> item(key = "no-results") {
                        EmptyState(
                            icon = AppIcon.Search,
                            title = stringResource(R.string.hv_empty_search_title),
                            body = stringResource(R.string.hv_empty_search_body),
                        )
                    }

                    else -> items(
                        items = visible,
                        key = { it.guid },
                        contentType = { "server" },
                    ) { server ->
                        ServerRow(
                            name = server.displayName,
                            countryCode = server.countryCode,
                            selected = !autoSelect && server.guid == selectedGuid,
                            onClick = { onSelect(server.guid) },
                            caption = stringResource(
                                if (server.official) R.string.hv_official_server else R.string.hv_nav_home
                            ),
                        ) {
                            PingBadge(pingMs = ping.of(server), valueMinWidth = PingColumnWidth)
                        }
                    }
                }
            }
            if (servers.isNotEmpty()) {
                Box(Modifier.matchParentSize().navigationBarsPadding()) {
                    PingFab(progress = ping.progressOf(domain), enabled = pingEnabled, onClick = onPing)
                }
            }
        }
    }
}

@Composable
private fun SmartAutoSelectRow(
    selected: Boolean,
    fastestLabel: String?,
    onClick: () -> Unit,
) {
    val brush = remember { Brush.horizontalGradient(listOf(Color(0xFF0B2C9E), Color(0xFF0B6FD6))) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(CardShape)
            .background(brush)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 74.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(Color.White.copy(alpha = 0.14f), ControlShape),
            contentAlignment = Alignment.Center,
        ) {
            DrawIcon(AppIcon.Bolt, Color.White, Modifier.size(24.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 13.dp),
        ) {
            Text(
                text = stringResource(R.string.hv_auto_title),
                color = Color.White,
                fontSize = 15.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = fastestLabel?.let { stringResource(R.string.hv_auto_fastest, it) }
                    ?: stringResource(R.string.hv_auto_body),
                color = Color(0xFFDCEBFF),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) DrawIcon(AppIcon.Check, Color.White, Modifier.size(22.dp), strokeWidth = 2.4f)
    }
}

/**
 * Source management for one domain. URLs are write-only: they can be entered once and are
 * never shown again, not even masked in a tooltip, log, share sheet or accessibility label.
 */
@Composable
fun SourceManagerScreen(
    domain: ConfigDomain,
    sources: List<SourceUi>,
    refreshing: Boolean,
    onBack: () -> Unit,
    onAddSource: () -> Unit,
    onRefreshAll: () -> Unit,
    onRefreshSource: (String) -> Unit,
    onRemoveSource: (String) -> Unit,
    onDonate: (() -> Unit)? = null,
) {
    var removeTarget by remember { mutableStateOf<SourceUi?>(null) }

    removeTarget?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.hv_source_remove_title),
            message = stringResource(R.string.hv_source_remove_body, target.name, target.serverCount),
            confirmLabel = stringResource(R.string.hv_action_remove),
            destructive = true,
            onDismiss = { removeTarget = null },
            onConfirm = {
                removeTarget = null
                onRemoveSource(target.id)
            },
        )
    }

    HardVpnPage {
        ScreenHeader(
            title = stringResource(R.string.hv_sources_title),
            subtitle = stringResource(
                if (domain == ConfigDomain.Home) R.string.hv_nav_home else R.string.hv_nav_explore
            ),
            onBack = onBack,
            action = {
                HeaderIconButton(
                    icon = AppIcon.Refresh,
                    label = stringResource(R.string.hv_action_refresh),
                    enabled = !refreshing && sources.isNotEmpty(),
                    onClick = onRefreshAll,
                )
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.hv_sources_note),
                color = Muted,
                fontSize = 13.sp,
                lineHeight = 21.sp,
            )
            if (sources.isEmpty()) {
                EmptyState(
                    icon = AppIcon.Layers,
                    title = stringResource(R.string.hv_sources_empty),
                    body = stringResource(R.string.hv_empty_body),
                )
            } else {
                sources.forEach { source ->
                    key(source.id) {
                        SourceRow(
                            source = source,
                            refreshing = refreshing,
                            onRefresh = { onRefreshSource(source.id) },
                            onRemove = if (source.builtIn) null else ({ removeTarget = source }),
                        )
                    }
                }
            }
            PrimaryButton(
                text = stringResource(R.string.hv_source_add),
                onClick = onAddSource,
                modifier = Modifier.fillMaxWidth(),
                enabled = !refreshing,
            )
            if (onDonate != null) {
                PrimaryButton(
                    text = stringResource(R.string.hv_donate_server),
                    onClick = onDonate,
                    modifier = Modifier.fillMaxWidth(),
                    outlined = true,
                )
            }
        }
    }
}

@Composable
private fun SourceRow(
    source: SourceUi,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    HardVpnCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = source.name,
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.hv_server_count, source.serverCount) +
                            " · " + lastUpdatedLabel(source.lastUpdatedAt),
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
                if (source.failedLastRefresh) {
                    Text(
                        text = stringResource(R.string.hv_source_failed),
                        color = Gold,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
            HeaderIconButton(
                icon = AppIcon.Refresh,
                label = stringResource(R.string.hv_source_refresh, source.name),
                enabled = !refreshing,
                onClick = onRefresh,
            )
            if (onRemove != null) {
                HeaderIconButton(
                    icon = AppIcon.Trash,
                    label = stringResource(R.string.hv_source_remove, source.name),
                    onClick = onRemove,
                    tint = Danger,
                )
            }
        }
    }
}

@Composable
internal fun lastUpdatedLabel(timestamp: Long): String {
    if (timestamp <= 0L) return stringResource(R.string.hv_updated_never)
    val minutes = ((System.currentTimeMillis() - timestamp) / 60_000L).coerceAtLeast(0L).toInt()
    return when {
        minutes < 1 -> stringResource(R.string.hv_updated_now)
        minutes < 60 -> stringResource(R.string.hv_updated_minutes, minutes)
        minutes < 1440 -> stringResource(R.string.hv_updated_hours, minutes / 60)
        else -> stringResource(R.string.hv_updated_days, minutes / 1440)
    }
}

/** The link is cleared with the dialog and never saved to instance state. */
@Composable
fun AddSourceDialog(
    domain: ConfigDomain,
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String) -> Unit,
) {
    var name by rememberSaveable(domain) { mutableStateOf("") }
    var url by remember(domain) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardColor,
        titleContentColor = Color.White,
        textContentColor = Muted,
        title = { Text(text = stringResource(R.string.hv_source_add), fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.hv_sources_note),
                    color = Muted,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                HardVpnTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = stringResource(R.string.hv_source_name),
                    contentDescription = stringResource(R.string.hv_source_name),
                )
                HardVpnTextField(
                    value = url,
                    onValueChange = { url = it },
                    placeholder = stringResource(R.string.hv_source_url),
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                    contentDescription = stringResource(R.string.hv_source_url),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, url) },
                enabled = name.isNotBlank() && url.isNotBlank(),
            ) {
                Text(
                    text = stringResource(R.string.hv_action_add),
                    color = if (name.isNotBlank() && url.isNotBlank()) LightBlue
                    else Muted.copy(alpha = 0.5f),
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
