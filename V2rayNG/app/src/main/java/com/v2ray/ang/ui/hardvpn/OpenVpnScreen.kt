package com.v2ray.ang.ui.hardvpn

import android.icu.text.DateFormat
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.SimpleDateFormat
import android.os.SystemClock
import android.text.format.DateFormat as AndroidDateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.hardvpn.data.openvpn.openVpnOrder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** How long the list must be left alone before a finished test may reorder it. */
private const val SORT_QUIET_MS = 800L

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
 * @param pings milliseconds measured by this device, by server id
 * @param onPing starts a latency test; false when none can run now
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
    pings: Map<String, Long>,
    failedIds: Set<String>,
    pingRunning: Boolean,
    pingProgress: Float,
    onPing: () -> Boolean,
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
    // Fastest first, servers that just failed last. Rows never move under a finger: a new order waits until the test has finished
    // and an untouched list is at its top, unless the user asked for the test.
    val order = pings to failedIds
    var ranking by remember { mutableStateOf(order) }
    var sortRequested by remember { mutableStateOf(false) }
    // Not Compose state: a finger moving over the list must not recompose the screen.
    val lastTouchAt = remember { AtomicLong() }
    val listState = rememberLazyListState()
    LaunchedEffect(order, pingRunning) {
        if (pingRunning) return@LaunchedEffect
        val requested = sortRequested
        sortRequested = false
        if (ranking == order) return@LaunchedEffect
        while (!requested) {
            snapshotFlow { !listState.isScrollInProgress && !listState.canScrollBackward }.first { it }
            val quiet = SystemClock.uptimeMillis() - lastTouchAt.get()
            if (quiet >= SORT_QUIET_MS) break
            delay(SORT_QUIET_MS - quiet)
        }
        ranking = order
        // Otherwise the list would follow its former first row to that row's new place.
        listState.requestScrollToItem(0)
    }
    val visible = remember(labelled, queryKey, ranking) {
        val matching = if (queryKey.isEmpty()) labelled else labelled.filter { queryKey in it.searchIndex }
        val (measured, failed) = ranking
        matching.sortedWith(compareBy(openVpnOrder(measured, failed)) { it.row.id })
    }
    val selected = remember(labelled, selectedId) { labelled.firstOrNull { it.row.id == selectedId } }

    HardVpnPage(
        backdrop = { MapStrip() },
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
                        body = stringResource(R.string.hardvpn_ovpn_loading_body),
                    )
                } else {
                    EmptyState(
                        icon = AppIcon.OpenVpn,
                        title = stringResource(
                            if (refreshFailed) R.string.hardvpn_ovpn_download_failed_title else R.string.hv_empty_title
                        ),
                        body = stringResource(
                            if (refreshFailed) R.string.hardvpn_ovpn_download_failed_body else R.string.hv_openvpn_empty_body
                        ),
                    )
                    PrimaryButton(
                        text = stringResource(
                            if (refreshFailed) R.string.hardvpn_ovpn_retry else R.string.hv_action_refresh
                        ),
                        onClick = onRefresh,
                    )
                }
            }
            return@HardVpnPage
        }

        ListSheet {
            if (refreshFailed) {
                ListBanner(stringResource(R.string.hv_openvpn_refresh_failed), AppIcon.Info, Gold, Gold)
            } else if (lastUpdatedAt > 0L) {
                ListBanner(
                    text = stringResource(R.string.hv_last_update, updateMoment(lastUpdatedAt, locale)),
                    icon = AppIcon.Check,
                    accent = HardGreen,
                    textColor = Color(0xFFBFF5E0),
                )
            }
            SearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.hv_search_hint),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Box(Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            // Only watches; rows and scrolling still receive every event.
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    lastTouchAt.set(SystemClock.uptimeMillis())
                                }
                            }
                        },
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = PingFabClearance),
                ) {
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
                            caption = stringResource(
                                if (server.row.id in failedIds) R.string.hardvpn_ovpn_recently_failed
                                else R.string.hv_public_server
                            ),
                            trailing = {
                                PingBadge(pingMs = pings[server.row.id], valueMinWidth = PingColumnWidth)
                            },
                        )
                    }
                }
                PingFab(
                    progress = pingProgress.takeIf { pingRunning },
                    enabled = phase != ConnectionPhase.Connecting && phase != ConnectionPhase.Disconnecting,
                    onClick = { sortRequested = onPing() },
                )
            }
        }
    }
}

@Composable
private fun ListBanner(text: String, icon: AppIcon, accent: Color, textColor: Color) {
    Row(
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, bottom = 12.dp)
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DrawIcon(icon, accent, Modifier.size(18.dp), strokeWidth = 2f)
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "Today, 08:30" in the app's language; older lists show their date instead. */
@Composable
private fun updateMoment(timestamp: Long, locale: Locale): String {
    val context = LocalContext.current
    return remember(timestamp, locale) {
        val clock = if (AndroidDateFormat.is24HourFormat(context)) {
            SimpleDateFormat("HH:mm", locale)
        } else {
            DateFormat.getInstanceForSkeleton("hmma", locale)
        }
        val time = clock.format(Date(timestamp))
        val relative = RelativeDateTimeFormatter.getInstance(locale)
        val day = when {
            DateUtils.isToday(timestamp) -> RelativeDateTimeFormatter.Direction.THIS
            DateUtils.isToday(timestamp + DateUtils.DAY_IN_MILLIS) -> RelativeDateTimeFormatter.Direction.LAST
            else -> null
        }
        val date = if (day != null) {
            relative.format(day, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
        } else {
            DateFormat.getInstanceForSkeleton("MMMd", locale).format(Date(timestamp))
        }
        relative.combineDateAndTime(date, time)
    }
}
