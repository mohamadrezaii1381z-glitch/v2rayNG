package com.v2ray.ang.ui.hardvpn

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.DonatedServers
import com.v2ray.ang.util.Utils

/**
 * HardVPN navigation scaffold.
 *
 * The four bottom-navigation destinations are owned by [HardVpnViewModel.destination]. Picker,
 * source manager, Premium and Sponsors are full-screen overlays with their own back handling, so
 * the bottom navigation always shows exactly the four required destinations and nothing else.
 */
/** How long a temporary in-app feedback banner stays visible before auto-dismissing. */
private const val BANNER_AUTO_DISMISS_MS = 2_000L

/** How often a visible section checks whether its latency test is due. */
private const val PING_CHECK_INTERVAL_MS = 15_000L

@Composable
fun HardVpnApp(
    viewModel: HardVpnViewModel,
    onConnectRequest: (ConfigDomain) -> Unit,
    onWireGuardConnectRequest: (String) -> Unit,
    onDisconnect: () -> Unit,
    onOpenVpnConnectRequest: () -> Unit,
    onAboutRequest: () -> Unit,
    onTermsAccepted: () -> Unit,
    onExit: () -> Unit,
    onRecentConnectRequest: (HomeServer) -> Unit,
) = HardVpnTheme {
    val engineState by viewModel.uiState.collectAsStateWithLifecycle()
    val state = remember(engineState) { engineState.displayed() }
    if (!state.termsAccepted) {
        WelcomeScreen(
            onAccept = {
                viewModel.acceptTerms()
                onTermsAccepted()
            },
            onExit = onExit,
        )
        return@HardVpnTheme
    }

    // Lifecycle-gated traffic sampling: the daemon is only queried while the UI is resumed.
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    var isResumed by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            isResumed = event == Lifecycle.Event.ON_RESUME
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    var overlay by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(isResumed) { if (isResumed) viewModel.onAppOpened() }
    val openVpnVisible = isResumed && overlay == null && state.destination == HardVpnDestination.OpenVpn
    val hasOpenVpnServers = state.openVpn.servers.isNotEmpty()
    LaunchedEffect(openVpnVisible, hasOpenVpnServers) {
        if (!openVpnVisible || !hasOpenVpnServers) return@LaunchedEffect
        try {
            while (true) {
                viewModel.pingOpenVpnIfDue()
                kotlinx.coroutines.delay(PING_CHECK_INTERVAL_MS)
            }
        } finally {
            viewModel.cancelOpenVpnPing()
        }
    }
    var addSourceDomain by rememberSaveable { mutableStateOf<ConfigDomain?>(null) }

    BackHandler(enabled = overlay != null) { overlay = null }

    fun handleConnectToggle(domain: ConfigDomain) {
        // Home shows the status of any connection, so its button ends whichever one is running.
        val owned = domain == ConfigDomain.Home ||
                (!state.tracksInProcessTunnel && state.activeDomain == domain)
        when {
            // Same owner: disconnect. Different owner: the centralized coordinator stops
            // the current connection, confirms termination, then starts the new one.
            state.isConnected && owned -> onDisconnect()
            state.phase == ConnectionPhase.Connecting -> viewModel.cancelConnection()
            domain != ConfigDomain.Home -> onConnectRequest(domain)
            else -> {
                // Home always has a target: the last server that worked, or the best one.
                val target = lastUsedServer(state) ?: homeTarget(state)?.takeIf { it.kind != RecentKind.Home }
                when {
                    target != null -> onRecentConnectRequest(target)
                    homeFallback(state) == RecentKind.Explore -> onConnectRequest(ConfigDomain.Explore)
                    else -> onConnectRequest(ConfigDomain.Home)
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (overlay) {
            "homePicker" -> ServerPickerScreen(
                domain = ConfigDomain.Home,
                servers = state.home.servers,
                selectedGuid = state.selectedHome,
                autoSelect = state.autoSelect,
                loading = state.homeLoading,
                refreshing = state.refreshing,
                ping = state.ping,
                pingEnabled = !state.isBusy,
                onSelect = {
                    viewModel.selectServer(ConfigDomain.Home, it)
                    overlay = null
                },
                onSelectAuto = {
                    viewModel.selectAutoMode()
                    overlay = null
                },
                onRefresh = { viewModel.refreshDomain(ConfigDomain.Home) },
                onPing = { viewModel.pingDomain(ConfigDomain.Home) },
                onManageSources = { overlay = "homeSources" },
                onAddSource = { addSourceDomain = ConfigDomain.Home },
                onBack = { overlay = null },
            )

            "homeSources" -> SourceManagerScreen(
                domain = ConfigDomain.Home,
                sources = state.home.sources,
                refreshing = state.refreshing,
                onBack = { overlay = "homePicker" },
                onAddSource = { addSourceDomain = ConfigDomain.Home },
                onRefreshAll = { viewModel.refreshDomain(ConfigDomain.Home) },
                onRefreshSource = { viewModel.refreshSource(ConfigDomain.Home, it) },
                onRemoveSource = { viewModel.removeSource(ConfigDomain.Home, it) },
            )

            "exploreSources" -> SourceManagerScreen(
                domain = ConfigDomain.Explore,
                sources = state.explore.sources,
                refreshing = state.refreshing,
                onBack = { overlay = null },
                onAddSource = { addSourceDomain = ConfigDomain.Explore },
                onRefreshAll = { viewModel.refreshDomain(ConfigDomain.Explore) },
                onRefreshSource = { viewModel.refreshSource(ConfigDomain.Explore, it) },
                onRemoveSource = { viewModel.removeSource(ConfigDomain.Explore, it) },
                onDonate = DonatedServers.formUrl?.let { url -> { Utils.openUri(context, url) } },
            )

            "premium" -> PremiumScreen(onBack = { overlay = null })

            "sponsors" -> SponsorsScreen(onBack = { overlay = null })

            else -> when (state.destination) {
                HardVpnDestination.Home -> HomeScreen(
                    state = state,
                    isResumed = isResumed,
                    onToggleConnection = { handleConnectToggle(ConfigDomain.Home) },
                    onAutomaticConnect = {
                        viewModel.selectAutoMode()
                        onConnectRequest(ConfigDomain.Home)
                    },
                    onPremiumClick = { overlay = "premium" },
                    onServerCardClick = { overlay = "homePicker" },
                    onRecentClick = onRecentConnectRequest,
                    onSponsorsClick = { overlay = "sponsors" },
                    onAboutClick = onAboutRequest,
                    onSampleTraffic = { viewModel.sampleTraffic() },
                    onDestination = { viewModel.onDestinationSelected(it) },
                )

                HardVpnDestination.ExploreVpn -> ExploreVpnScreen(
                    state = state,
                    onSelect = { viewModel.selectServer(ConfigDomain.Explore, it) },
                    onRefresh = { viewModel.refreshDomain(ConfigDomain.Explore) },
                    onPing = { viewModel.pingDomain(ConfigDomain.Explore) },
                    onManageSources = { overlay = "exploreSources" },
                    onAddSource = { addSourceDomain = ConfigDomain.Explore },
                    onConnectToggle = { handleConnectToggle(ConfigDomain.Explore) },
                    onDestination = { viewModel.onDestinationSelected(it) },
                )

                HardVpnDestination.WireGuard -> WireGuardScreen(
                    state = state,
                    isResumed = isResumed,
                    onImport = { name, text -> viewModel.importWireGuardConfig(name, text) },
                    onConnect = { profileId -> onWireGuardConnectRequest(profileId) },
                    onDisconnect = { viewModel.disconnect() },
                    onCancelConnection = { viewModel.cancelConnection() },
                    onDeleteProfile = { viewModel.deleteWireGuardProfile(it) },
                    onDestination = { viewModel.onDestinationSelected(it) },
                )

                HardVpnDestination.OpenVpn -> {
                    val openVpn = state.openVpn
                    val rows = remember(openVpn.servers) {
                        openVpn.servers.map { OpenVpnServerRow(it.id, it.name, it.countryCode, it.sourceName) }
                    }
                    val ownsTunnel = openVpn.activeServerId != null &&
                            openVpn.activeServerId == openVpn.selectedServerId
                    OpenVpnScreen(
                        servers = rows,
                        selectedId = openVpn.selectedServerId,
                        phase = state.phase,
                        isActive = state.attempt?.let {
                            it.owner == ConnectionOwner.OpenVpn && (it.id == null || it.id == openVpn.selectedServerId)
                        } ?: ownsTunnel,
                        lastUpdatedAt = openVpn.lastUpdatedAt,
                        loading = openVpn.loading,
                        refreshing = openVpn.refreshing,
                        refreshFailed = openVpn.refreshFailed,
                        onSelect = { viewModel.selectOpenVpnServer(it) },
                        pings = openVpn.pings,
                        failedIds = openVpn.failedIds,
                        pingRunning = openVpn.pingRunning,
                        pingProgress = openVpn.pingProgress,
                        onPing = { viewModel.pingOpenVpn() },
                        onRefresh = { viewModel.refreshOpenVpn() },
                        onConnectToggle = {
                            when {
                                state.isConnected && ownsTunnel -> onDisconnect()
                                state.phase == ConnectionPhase.Connecting -> viewModel.cancelConnection()
                                else -> onOpenVpnConnectRequest()
                            }
                        },
                        onDestination = { viewModel.onDestinationSelected(it) },
                        destination = state.destination,
                    )
                }
            }
        }

        // Transient, honest feedback. Every banner auto-dismisses after ~2 seconds;
        // a newer banner cancels the previous banner's dismissal timer because the
        // effect is keyed by banner id. Banners never contain configuration data.
        val banner = state.banner
        LaunchedEffect(banner?.id) {
            if (banner != null) {
                kotlinx.coroutines.delay(BANNER_AUTO_DISMISS_MS)
                viewModel.dismissBanner(banner.id)
            }
        }
        AnimatedVisibility(
            visible = banner != null,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(top = 8.dp),
        ) {
            if (banner != null) {
                Column {
                    InfoBanner(
                        message = banner.message,
                        isError = banner.isError,
                        onDismiss = { viewModel.dismissBanner(banner.id) },
                    )
                }
            }
        }
    }

    addSourceDomain?.let { domain ->
        AddSourceDialog(
            domain = domain,
            onDismiss = { addSourceDomain = null },
            onConfirm = { name, url ->
                addSourceDomain = null
                viewModel.addSource(domain, name, url)
            },
        )
    }
}
