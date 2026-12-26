package com.v2ray.ang.ui.hardvpn

import android.app.Application
import android.content.Intent
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.service.WireGuardSessionService
import com.v2ray.ang.ui.hardvpn.data.AutoConnectPolicy
import com.v2ray.ang.ui.hardvpn.data.AutoSelectPolicy
import com.v2ray.ang.ui.hardvpn.data.ConnectTarget
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.EngineStopPolicy
import com.v2ray.ang.ui.hardvpn.data.ExclusiveTunnel
import com.v2ray.ang.ui.hardvpn.data.HardVpnConnectionCoordinator
import com.v2ray.ang.ui.hardvpn.data.HardVpnEngine
import com.v2ray.ang.ui.hardvpn.data.HardVpnRepository
import com.v2ray.ang.ui.hardvpn.data.NetworkPath
import com.v2ray.ang.ui.hardvpn.data.PingSchedule
import com.v2ray.ang.ui.hardvpn.data.UpdateRoute
import com.v2ray.ang.ui.hardvpn.data.networkChanges
import com.v2ray.ang.ui.hardvpn.data.ServerListUpdateWorker
import com.v2ray.ang.ui.hardvpn.data.ServerPingRunner
import com.v2ray.ang.ui.hardvpn.data.SwitchPolicy
import com.v2ray.ang.ui.hardvpn.data.TunnelResponseMonitor
import com.v2ray.ang.ui.hardvpn.data.WireGuardConfigSupport
import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnEngine
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnLatencyProbe
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnRepository
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSessionState
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnUpdateWorker
import com.v2ray.ang.ui.hardvpn.data.openvpn.openVpnOrder
import com.v2ray.ang.ui.hardvpn.data.isMissingEncryptionError
import com.v2ray.ang.ui.hardvpn.data.toOwner
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

data class UiBanner(
    val id: String = UUID.randomUUID().toString(),
    val message: String,
    val isError: Boolean = false,
)

data class HardVpnUiState(
    val destination: HardVpnDestination = HardVpnDestination.Home,
    val phase: ConnectionPhase = ConnectionPhase.Disconnected,
    val statusMessage: String? = null,
    val sessionStartedAt: Long = 0L,
    val downloadSpeed: Long = 0L,
    val uploadSpeed: Long = 0L,
    val totalDownload: Long = 0L,
    val totalUpload: Long = 0L,
    val home: DomainSnapshot = DomainSnapshot(),
    val explore: DomainSnapshot = DomainSnapshot(),
    val selectedHome: String? = null,
    val selectedExplore: String? = null,
    val selectedManual: String? = null,
    val autoSelect: Boolean = false,
    val activeDomain: ConfigDomain = ConfigDomain.Home,
    val activeServerName: String = "",
    val activeServerCountryCode: String? = null,
    val activeServerLocation: String = "",
    val activeServerPing: Long? = null,
    val activeSourceLabel: String = "",
    val homeLoading: Boolean = false,
    val exploreLoading: Boolean = false,
    val refreshing: Boolean = false,
    val ping: PingUiState = PingUiState(),
    val banner: UiBanner? = null,
    val wireGuard: WireGuardUiState = WireGuardUiState(),
    val openVpn: OpenVpnUiState = OpenVpnUiState(),
    val termsAccepted: Boolean = true,
    val recents: List<RecentEntry> = emptyList(),
    /** The Home choice is newer than the last successful connection, so it goes first. */
    val homeChosen: Boolean = false,
    /** A connect tap was accepted and the previous tunnel is still being closed for it. */
    val connectRequested: Boolean = false,
    /** What the newest connect tap asked for, kept until its attempt or cancellation has settled. */
    val connectTarget: ConnectTarget? = null,
    /**
     * The app chooses the server: from the tap on the automatic server, or from the failure of the
     * last server, until that connection ends, is cancelled or the user chooses one.
     */
    val automatic: Boolean = false,
    /** Servers are being tested or tried one after another; the screens show one Connecting. */
    val autoSearching: Boolean = false,
) {
    val isConnected: Boolean get() = phase == ConnectionPhase.Connected
    val isBusy: Boolean get() = phase == ConnectionPhase.Connecting ||
            phase == ConnectionPhase.Disconnecting

    /**
     * Target of the attempt on screen, from the tap until it is connected, failed or cancelled.
     * The engines learn it later and forget it earlier, so until then their own ids would show
     * the previous server for a moment.
     */
    val attempt: ConnectTarget? get() = connectTarget?.takeIf { connectRequested || isBusy || autoSearching }

    /** Nothing connected before and no server was chosen by hand, so there is none to offer. */
    val firstUse: Boolean get() = recents.isEmpty() && !homeChosen

    /**
     * Home shows the lightning of the automatic server instead of a server. During a search it
     * stays until one is connected, so the flags of the tried servers do not flash by.
     */
    val showsAutomatic: Boolean get() = !isConnected &&
            (automatic || (firstUse && !isBusy && attempt == null))

    /**
     * The lists are only measured by themselves without a connection: a tunnel can falsify the
     * values, and a connection being built must not share the network with tests.
     */
    val allowsAutoPing: Boolean get() = termsAccepted && !connectRequested && !autoSearching && !refreshing &&
            !tracksInProcessTunnel && !isConnected && !isBusy

    fun serversOf(domain: ConfigDomain): List<SafeServer> = when (domain) {
        ConfigDomain.Home -> home.servers
        ConfigDomain.Explore -> explore.servers
        ConfigDomain.Manual -> emptyList()
    }

    /** WireGuard and OpenVPN run in this process, so Xray daemon reports do not describe them. */
    val tracksInProcessTunnel: Boolean get() = wireGuard.activeProfileId != null ||
            openVpn.activeServerId != null

    /**
     * What the screens show: a switch is one Connecting from the tap on, without the stop of the
     * previous tunnel in between, and so is an automatic search with all its attempts. [phase] keeps the engine's own state for every decision.
     */
    fun displayed(): HardVpnUiState =
        if (connectRequested || autoSearching) copy(phase = ConnectionPhase.Connecting, statusMessage = null) else this
}

/**
 * Single owner of HardVPN screen state.
 *
 * Every connection value is derived from a daemon broadcast, every traffic value from the
 * daemon's own counters, and every server list from the profile storage of one domain only.
 * Nothing here simulates a connection or invents a ping.
 */
class HardVpnViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AngApplication
    val repository = HardVpnRepository(app)
    private val engine = HardVpnEngine(app)
    private val wireGuardEngine = WireGuardEngine.get(app)
    private val openVpnEngine = OpenVpnEngine.get(app)
    private val pingRunner = ServerPingRunner(engine)
    private val openVpnRepository = OpenVpnRepository(app)
    private val openVpnLatencyProbe = OpenVpnLatencyProbe()
    private var openVpnPingJob: Job? = null

    /** OpenVPN servers at the last test, so a new list is measured once and not in a loop. */
    private var openVpnMeasuredIds = emptySet<String>()

    /** Server chosen by [prepareOpenVpnConnection], consumed by [startOpenVpn]. */
    private var pendingOpenVpnServer: Pair<String, OpenVpnConfig>? = null

    /** Profile chosen by [prepareWireGuardConnection], consumed by [startWireGuard]. */
    @Volatile
    private var pendingWireGuardProfileId: String? = null

    /** Resolved per call, so a language change in the app applies without a restart. */
    private fun localized(@StringRes id: Int, vararg args: Any): String =
        AppLocaleManager.localizedContext(app).getString(id, *args)

    private val _uiState = MutableStateFlow(HardVpnUiState(termsAccepted = repository.termsAccepted()))
    val uiState: StateFlow<HardVpnUiState> = _uiState.asStateFlow()

    /** Android's VPN question, waiting for the screen to show it. */
    private val _consentRequest = MutableStateFlow<Intent?>(null)
    val consentRequest: StateFlow<Intent?> = _consentRequest.asStateFlow()
    private var startAfterConsent: (() -> Unit)? = null

    /** The request that runs or waits; requests follow each other through it. */
    private var requestJob: Job? = null
    private val switchPolicy = SwitchPolicy()

    /** The running search of [connectAutomatically]. */
    private var automaticJob: Job? = null

    /** The server in use is not confirmed to answer yet, so it does not count as recent. */
    private var holdRecent = false

    private val connectGuard = AtomicBoolean(false)
    private var connectTimeoutJob: Job? = null
    private var lastTrafficRequestAt = 0L
    private var lastTrafficUplink = 0L
    private var lastTrafficDownlink = 0L
    private var lastTrafficSampleAt = 0L
    private var pendingDomain: ConfigDomain = ConfigDomain.Home

    /** Xray server of the start in progress; it becomes recent only when the daemon confirms it. */
    private var pendingRecent: RecentEntry? = null

    /**
     * Operation id of the newest connection request, issued by
     * [HardVpnConnectionCoordinator.nextOperation]. Asynchronous callbacks (such as the
     * connect-timeout) compare their captured id against the coordinator's current id and
     * ignore themselves when a newer request has superseded them.
     */
    @Volatile
    private var connectionOperation: Long = 0L

    /** An Xray start was requested and the daemon has neither confirmed nor refused it yet. */
    private var engineStartUnconfirmed = false

    /** The shown error came from the daemon, whose following stop report must not erase it. */
    private var engineFailed = false

    private var wireGuardResponse = TunnelResponseMonitor()

    /** When the user last cancelled an Xray start, null once the daemon stopped. */
    private var engineStartCancelledAt: Long? = null
    private var initialized = false

    private val screenVisible = MutableStateFlow(false)
    private var pingJob: Job? = null
    private var sourceSync: Job? = null

    /** Server ids at the last run, so a refreshed source is measured once and not in a loop. */
    private val measuredIds = mutableMapOf<ConfigDomain, Set<String>>()

    init {
        collectEngineEvents()
        refreshAll()
        keepListsMeasured()
        keepListsFresh()
        // First-launch geodata initialization, off the main thread: install
        // geosite.dat/geoip.dat from the APK assets as soon as HardVPN opens
        // so a fresh install can connect without ever opening the upstream
        // main screen. startEngine() re-checks before the
        // core starts, so this is an optimization, not the only guarantee.
        viewModelScope.launch {
            withContext(Dispatchers.IO) { engine.prepareGeoAssets() }
        }
        reconcileWireGuardSession()
        reconcileOpenVpnSession()
        loadOpenVpn()
        OpenVpnUpdateWorker.schedule(app)
        ServerListUpdateWorker.schedule(app)
        syncSources()
    }

    /** Downloads lists that are missing or about a day old; the others are left alone. */
    private fun syncSources(asked: Boolean = false) {
        if (sourceSync?.isActive == true) return
        sourceSync = viewModelScope.launch {
            repository.syncSources(updateRoute(), asked).forEach { loadDomain(it) }
        }
    }

    private fun updateRoute(): UpdateRoute? = UpdateRoute.current(app, vpnConnected = _uiState.value.isConnected)

    /**
     * Updates day-old lists while the app is open. Another network or a new VPN connection is a
     * chance for lists that failed before; [ListRetryPolicy] keeps the number of tries low. The
     * background workers do the same work when the app is closed.
     */
    private fun keepListsFresh() {
        viewModelScope.launch {
            combine(screenVisible, networkChanges(app), uiState) { visible, network, state ->
                UpdateMoment(
                    visible = visible,
                    network = network,
                    connected = state.isConnected,
                    allowed = state.termsAccepted && !state.isBusy && !state.connectRequested && !state.autoSearching,
                )
            }.distinctUntilChanged().collectLatest { moment ->
                if (moment.network == null || !moment.allowed) return@collectLatest
                delay(LIST_UPDATE_SETTLE_MS)
                while (true) {
                    // One that started before this change is still trying the old way out.
                    sourceSync?.join()
                    uiState.first { !it.openVpn.refreshing && !it.openVpn.loading && !it.refreshing }
                    syncSources()
                    refreshOpenVpnIfDue()
                    sourceSync?.join()
                    uiState.first { !it.openVpn.refreshing }
                    if (!moment.visible) break
                    delay(if (hasEmptyList()) EMPTY_LIST_CHECK_MS else LIST_CHECK_MS)
                }
            }
        }
    }

    private data class UpdateMoment(val visible: Boolean, val network: Long?, val connected: Boolean, val allowed: Boolean)

    private fun hasEmptyList(): Boolean = _uiState.value.let { state ->
        MEASURED_LISTS.any { state.serversOf(it).isEmpty() && repository.sourceIds(it).isNotEmpty() } ||
                state.openVpn.servers.isEmpty() && openVpnRepository.sources.isNotEmpty()
    }

    /**
     * Adopts or clears the WireGuard session state on (re)launch.
     *
     * The engine and this UI live in the same process, so a tunnel can only
     * still be UP when the process survived an activity teardown. The backend
     * is queried directly — never inferred from stored flags — and:
     *  - UP with a persisted profile id → adopt it honestly (handshake
     *    confirmed → Connected; not yet → Connecting/"Waiting for first
     *    handshake" with the handshake watch resumed; ownership marked; a
     *    valid idle tunnel is never torn down just for lacking a handshake);
     *  - UNKNOWN (a start or stop of the previous screen is still running) →
     *    wait for it, and never treat it as DOWN;
     *  - anything else → clear the persisted id and ensure no stale session
     *    notification survives, so the UI can never claim a dead tunnel.
     */
    private fun reconcileWireGuardSession() {
        viewModelScope.launch {
            val operationAtLaunch = HardVpnConnectionCoordinator.currentOperation()
            var state = wireGuardEngine.state()
            var waited = 0L
            while (state == WireGuardEngine.TunnelState.UNKNOWN && waited < WG_TRANSITION_TIMEOUT_MS) {
                delay(STOP_CONFIRM_POLL_MS)
                waited += STOP_CONFIRM_POLL_MS
                state = wireGuardEngine.state()
            }
            // The user already started something else here; that operation owns the state now.
            if (!HardVpnConnectionCoordinator.isCurrent(operationAtLaunch)) return@launch
            val persisted = repository.wireGuardActiveProfileId()
            if (state == WireGuardEngine.TunnelState.UNKNOWN) {
                if (persisted != null) {
                    _uiState.value = _uiState.value.copy(
                        phase = ConnectionPhase.Error,
                        statusMessage = localized(R.string.hardvpn_msg_wg_stop_unconfirmed),
                        wireGuard = _uiState.value.wireGuard.copy(activeProfileId = persisted),
                    )
                }
                return@launch
            }
            if (state == WireGuardEngine.TunnelState.UP && persisted != null) {
                val configText = repository.wireGuardConfigText(persisted)
                if (configText == null) {
                    // Profile deleted underneath: an unattributable tunnel cannot
                    // be presented honestly, so it is torn down through the backend.
                    withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
                    repository.setWireGuardActiveProfileId(null)
                    WireGuardSessionService.stop(app)
                    return@launch
                }
                HardVpnConnectionCoordinator.markActive(ConnectionOwner.WireGuard)
                WireGuardSessionService.start(app)
                // Owns the operation slot: cancelConnection tears the adopted
                // tunnel down and the handshake watch stops when superseded.
                val operation = HardVpnConnectionCoordinator.nextOperation()
                connectionOperation = operation
                val handshaked = withContext(Dispatchers.IO) { wireGuardEngine.lastHandshakeSeconds() > 0L }
                if (handshaked) {
                    _uiState.value = _uiState.value.copy(
                        phase = ConnectionPhase.Connected,
                        statusMessage = null,
                        // Start time of a predating session is unknown; 0 means exactly that.
                        sessionStartedAt = 0L,
                        wireGuard = _uiState.value.wireGuard.copy(activeProfileId = persisted),
                    )
                } else {
                    // Established but unconfirmed: resume the wait — Connected only
                    // after a real handshake, and a valid idle tunnel is kept.
                    _uiState.value = _uiState.value.copy(
                        phase = ConnectionPhase.Connecting,
                        statusMessage = null,
                        sessionStartedAt = 0L,
                        wireGuard = _uiState.value.wireGuard.copy(activeProfileId = persisted),
                    )
                    val keepaliveConfigured = withContext(Dispatchers.IO) {
                        runCatching { wireGuardEngine.hasPersistentKeepalive(configText) }
                            .getOrDefault(false)
                    }
                    if (keepaliveConfigured) {
                        enforceHandshakeBound(operation)
                    } else {
                        watchFirstHandshake(operation)
                    }
                }
            } else {
                if (state == WireGuardEngine.TunnelState.UP) {
                    // UP without a persisted owner: the single-owner rule wins, so
                    // the tunnel is torn down through the real backend.
                    withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
                }
                if (persisted != null) repository.setWireGuardActiveProfileId(null)
                WireGuardSessionService.stop(app)
            }
        }
    }

    // ------------------------------------------------------------------
    // Engine events
    // ------------------------------------------------------------------

    private fun collectEngineEvents() {
        viewModelScope.launch {
            engine.engineEvents.collect { event ->
                when (event) {
                    HardVpnEngine.EngineEvent.Running -> onEngineRunning()
                    HardVpnEngine.EngineEvent.NotRunning -> onEngineStopped()
                    HardVpnEngine.EngineEvent.StartSuccess -> onEngineStarted()
                    is HardVpnEngine.EngineEvent.StartFailure -> onEngineFailure(event.message)
                    HardVpnEngine.EngineEvent.StopSuccess -> onEngineStopped()
                    is HardVpnEngine.EngineEvent.Traffic -> onTrafficSample(
                        event.uplinkTotal,
                        event.downlinkTotal
                    )

                    // Followed by the caller that started the batch.
                    is HardVpnEngine.EngineEvent.PingResult, is HardVpnEngine.EngineEvent.PingEnded -> Unit
                }
            }
        }

        // Backend-reported tunnel teardown (revocation by another VPN, engine
        // service destruction): reflected immediately so the UI never keeps a
        // stale Connected for a tunnel the backend already closed.
        viewModelScope.launch {
            wireGuardEngine.stateChanges.collect { state ->
                // Ask again: a queued DOWN may belong to a tunnel that was replaced since.
                if (state == WireGuardEngine.TunnelState.DOWN &&
                    wireGuardEngine.state() == WireGuardEngine.TunnelState.DOWN
                ) onTunnelDownFromBackend()
            }
        }
        viewModelScope.launch {
            // A latency test must not share the network with a connection that is starting.
            uiState.map { (it.isBusy || it.connectRequested || it.autoSearching) to it.isConnected }
                .distinctUntilChanged().collect { (busy, connected) ->
                    if (busy) {
                        cancelOpenVpnPing()
                    } else {
                        // Settled: from here on the engine's own ids name the server in use.
                        _uiState.value = _uiState.value.let {
                            it.copy(connectTarget = null, automatic = it.automatic && connected)
                        }
                    }
                }
        }
        viewModelScope.launch {
            openVpnEngine.stateChanges.collect { state ->
                if (state == WireGuardEngine.TunnelState.DOWN &&
                    openVpnEngine.state() == WireGuardEngine.TunnelState.DOWN
                ) onOpenVpnDownFromBackend()
            }
        }
    }

    /**
     * The AmneziaWG backend reports the tunnel gone while this UI tracked it as
     * Connecting/Connected. Ownership is released only now, the session support
     * (persisted profile id + foreground notification) is cleared, and bumping
     * the operation id invalidates any in-flight connect result so a late UP
     * can never resurrect a tunnel the backend already closed.
     */
    private fun onTunnelDownFromBackend() {
        if (_uiState.value.wireGuard.activeProfileId == null) return
        val phase = _uiState.value.phase
        // Error is included for the failed-confirm case: a late DOWN event is the
        // confirmation that Error claimed was missing, so ownership can be released.
        if (phase != ConnectionPhase.Connected &&
            phase != ConnectionPhase.Connecting &&
            phase != ConnectionPhase.Error
        ) return
        HardVpnConnectionCoordinator.nextOperation()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        HardVpnConnectionCoordinator.markIdle()
        stopWireGuardSessionSupport()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Disconnected,
            statusMessage = null,
            sessionStartedAt = 0L,
            wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
        )
        showBanner(localized(R.string.hardvpn_msg_wg_stopped))
    }

    /**
     * A daemon Running/StartSuccess report means Xray really is up; by the
     * single-owner rule any tracked WireGuard session is over (the system
     * revoked it when the new VPN established). Clear the WireGuard session
     * bookkeeping first so a following backend DOWN event finds nothing to
     * clear and cannot misreport the now-running Xray session as stopped.
     */
    private fun clearWireGuardSessionIfTracking() {
        // Covers both the live UI state and a persisted id from a session this
        // ViewModel has not adopted yet (relaunch racing the register reply).
        if (_uiState.value.wireGuard.activeProfileId == null &&
            repository.wireGuardActiveProfileId() == null
        ) return
        // Invalidates a WireGuard start that is still running, so it cannot come up later.
        if (_uiState.value.wireGuard.activeProfileId != null) HardVpnConnectionCoordinator.nextOperation()
        stopWireGuardSessionSupport()
        _uiState.value = _uiState.value.copy(
            wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
        )
        // Enforce the single-owner rule from this side too: in VPN mode the system
        // has already revoked the tunnel when the new VPN established (this call is
        // then a no-op); in proxy-only mode no revoke happens, so the still-running
        // tunnel is torn down through its own backend instead of being leaked.
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
        }
    }

    private fun onEngineRunning() {
        val tracksWireGuard = _uiState.value.tracksInProcessTunnel
        // Nothing new, or an answer sent before the stop that is now in progress.
        if (!tracksWireGuard && (_uiState.value.isConnected ||
                    _uiState.value.phase == ConnectionPhase.Disconnecting)
        ) return
        engineStartUnconfirmed = false
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        clearWireGuardSessionIfTracking()
        clearOpenVpnSessionIfTracking()
        HardVpnConnectionCoordinator.markActive(repository.activeDomain().toOwner())
        val startedAt = engine.sessionStartedAtMillis()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connected,
            statusMessage = null,
            sessionStartedAt = startedAt,
        )
        if (startedAt <= 0L) {
            // The tunnel predates this app process; no honest start time is available.
            _uiState.value = _uiState.value.copy(sessionStartedAt = 0L)
        }
        resetTrafficBaseline()
        engine.requestTraffic()
    }

    private fun onEngineStarted() {
        engineStartUnconfirmed = false
        if (!_uiState.value.tracksInProcessTunnel) {
            // The stop in progress is repeated until the daemon confirms it.
            if (_uiState.value.phase == ConnectionPhase.Disconnecting) return
            if (EngineStopPolicy.isCancelledStart(engineStartCancelledAt, SystemClock.elapsedRealtime())) {
                engineStartCancelledAt = null
                viewModelScope.launch { stopEngineAndAwait() }
                return
            }
        }
        clearWireGuardSessionIfTracking()
        clearOpenVpnSessionIfTracking()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        HardVpnConnectionCoordinator.markActive(pendingDomain.toOwner())
        val startedAt = engine.sessionStartedAtMillis()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connected,
            statusMessage = null,
            sessionStartedAt = startedAt,
        )
        if (!holdRecent) {
            pendingRecent?.let(::recordRecent)
            pendingRecent = null
        }
        resetTrafficBaseline()
        engine.requestTraffic()
    }

    private fun onEngineStopped() {
        // A "not running" report from the daemon describes the Xray engine. During an
        // active WireGuard session that is expected and must not reset the shared
        // phase or release WireGuard ownership — only the backend's own tunnel
        // events (or a confirmed disconnect) may do that.
        if (_uiState.value.tracksInProcessTunnel) return
        engineStartCancelledAt = null
        if (engineFailed && _uiState.value.phase == ConnectionPhase.Error) {
            HardVpnConnectionCoordinator.markIdle()
            return
        }
        markEngineStopped()
    }

    /** Resets the shared connection state once the Xray daemon is known to be stopped. */
    private fun markEngineStopped() {
        engineStartUnconfirmed = false
        pendingRecent = null
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        HardVpnConnectionCoordinator.markIdle()
        lastTrafficUplink = 0L
        lastTrafficDownlink = 0L
        lastTrafficSampleAt = 0L
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Disconnected,
            statusMessage = null,
            sessionStartedAt = 0L,
            downloadSpeed = 0L,
            uploadSpeed = 0L,
            totalDownload = 0L,
            totalUpload = 0L,
        )
    }

    private fun onEngineFailure(rawMessage: String?) {
        engineStartUnconfirmed = false
        // A daemon start failure while a WireGuard session is tracked belongs to a
        // competing Xray start attempt, not to the tunnel this UI is showing; the
        // backend's own DOWN event decides the WireGuard session's fate.
        if (_uiState.value.tracksInProcessTunnel) return
        // The user already cancelled this start; the running stop reports the result.
        if (_uiState.value.phase == ConnectionPhase.Disconnecting ||
            EngineStopPolicy.isCancelledStart(engineStartCancelledAt, SystemClock.elapsedRealtime())
        ) return
        engineFailed = true
        pendingRecent = null
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        // Automatic selection must test again instead of returning to the same server.
        repository.setAutoPingMeasuredAt(0L)
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Error,
            statusMessage = sanitizeEngineMessage(rawMessage),
            sessionStartedAt = 0L,
        )
    }

    /**
     * Core error strings can mention the server address or port. Only a short, sanitised
     * explanation ever reaches the UI.
     */
    private fun sanitizeEngineMessage(raw: String?): String {
        val text = raw.orEmpty().trim()
        if (text.isEmpty()) return localized(R.string.hardvpn_msg_service_start_failed)
        if (isMissingEncryptionError(text)) return localized(R.string.hardvpn_msg_server_not_encrypted)
        val cleaned = text
            .replace(Regex("(?i)[a-z][a-z0-9+.-]*://\\S+"), " ")
            .replace(Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"), " ")
            .replace(Regex("(?i)\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.take(120).ifEmpty { localized(R.string.hardvpn_msg_service_start_failed) }
    }

    // ------------------------------------------------------------------
    // Connection lifecycle
    // ------------------------------------------------------------------

    /**
     * Resolves which server the engine should use and validates that one exists.
     * Returns false when there is nothing to connect to; the UI then shows the reason.
     *
     * @param replaceCurrent switches to the selected server even while another one of the same
     * section is connected; the running one is stopped and confirmed first, as for any switch
     * @param serverId a server of [domain] to use instead of its selection
     */
    private suspend fun prepareConnection(
        domain: ConfigDomain,
        replaceCurrent: Boolean = false,
        serverId: String? = null,
    ): Boolean {
        if (connectGuard.get() || _uiState.value.isBusy) return false
        if (!replaceCurrent && _uiState.value.isConnected && _uiState.value.activeDomain == domain &&
            !_uiState.value.tracksInProcessTunnel
        ) return false
        connectGuard.set(true)
        pendingDomain = domain
        connectionOperation = HardVpnConnectionCoordinator.nextOperation()
        val operation = connectionOperation
        HardVpnConnectionCoordinator.markPending(domain.toOwner())

        // Central mutual exclusion: a connection owned by another section must be fully
        // stopped (confirmed by the daemon's stopped state) before this one may start.
        // A running WireGuard tunnel holds the same single Android VPN slot, so it is
        // stopped through its own backend first in that case. The backend is asked
        // directly (not just the UI flag): UP *or UNKNOWN* blocks Xray until the
        // tunnel's termination is positively confirmed DOWN.
        val wireGuardState = withContext(Dispatchers.IO) { wireGuardEngine.state() }
        if (wireGuardState != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.wireGuard.activeProfileId != null
        ) {
            stopWireGuardAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (openVpnEngine.state() != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.openVpn.activeServerId != null
        ) {
            stopOpenVpnAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (mayEngineBeRunning()) {
            stopEngineAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
            // The confirmed stop released both; this request still needs them.
            connectGuard.set(true)
            HardVpnConnectionCoordinator.markPending(domain.toOwner())
        }

        val selected = if (serverId != null) {
            withContext(Dispatchers.IO) { repository.server(domain, serverId) }
        } else if (repository.isAutoSelect(domain)) null else withContext(Dispatchers.IO) {
            repository.selectedServer(domain)?.let { return@withContext it }
            // Loading moves a selection whose id changed with the last list update.
            val servers = if (domain == ConfigDomain.Manual) repository.loadManual() else repository.load(domain).servers
            val guid = repository.selectedGuid(domain)
            servers.firstOrNull { it.guid == guid }
        }
        val chosen = if (selected != null || serverId != null || domain == ConfigDomain.Manual) selected else {
            // Nothing selected, or that server is gone: the best one is used without asking.
            // Shown as Connecting, because testing can take seconds and must be cancellable.
            _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Connecting, statusMessage = null)
            val resolved = resolveAutoServer(domain, operation)
            // Cancelled meanwhile: the cancellation already reset the state and the guard.
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return false
            if (resolved == null) {
                _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnected)
            }
            resolved
        }

        if (chosen == null) {
            connectGuard.set(false)
            HardVpnConnectionCoordinator.markIdle()
            showBanner(
                when {
                    domain == ConfigDomain.Manual -> localized(R.string.hardvpn_msg_select_manual)
                    repository.eligibleServers(domain).isEmpty() -> localized(R.string.hardvpn_msg_no_servers_yet)
                    else -> localized(R.string.hardvpn_msg_auto_no_answer)
                },
                isError = true
            )
            return false
        }

        repository.selectServer(chosen.guid, domain)
        refreshActiveServer()
        pendingRecent = when (domain) {
            ConfigDomain.Home -> RecentKind.Home
            ConfigDomain.Explore -> RecentKind.Explore
            ConfigDomain.Manual -> null
        }?.let { RecentEntry(it, chosen.guid, chosen.displayName) }
        return true
    }

    /** After an error the daemon can still be running: a timeout proves nothing about it. */
    private fun mayEngineBeRunning(): Boolean =
        _uiState.value.isConnected || _uiState.value.phase == ConnectionPhase.Error

    /**
     * Stops the running engine and suspends until the daemon confirms termination
     * (phase leaves Disconnecting) or a bounded timeout elapses. The next connection is
     * never started before this returns.
     *
     * The request is repeated, because a single one is lost when the daemon is still
     * starting, and its confirmation is lost when the daemon dies; see [EngineStopPolicy].
     */
    private suspend fun stopEngineAndAwait() {
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        val startedAt = SystemClock.elapsedRealtime()
        while (true) {
            val handled = engine.stop()
            // A StopSuccess event may have finished this while the answer was on its way.
            if (_uiState.value.phase != ConnectionPhase.Disconnecting) return
            val waited = SystemClock.elapsedRealtime() - startedAt
            when (EngineStopPolicy.decide(handled, engineStartUnconfirmed, waited)) {
                EngineStopPolicy.Decision.Stopped -> {
                    // Keep engineStartCancelledAt: a very slow start may still report in.
                    markEngineStopped()
                    return
                }

                EngineStopPolicy.Decision.TimedOut -> break
                EngineStopPolicy.Decision.Retry -> Unit
            }
            var polled = 0L
            while (polled < STOP_REPEAT_MS) {
                delay(STOP_CONFIRM_POLL_MS)
                polled += STOP_CONFIRM_POLL_MS
                if (_uiState.value.phase != ConnectionPhase.Disconnecting) return
            }
        }
        // The daemon hangs. Ending its process frees the VPN slot, and only its silence
        // afterwards counts as stopped.
        if (withContext(Dispatchers.IO) { engine.forceStop() }) {
            repeat(FORCE_STOP_CHECKS) {
                delay(FORCE_STOP_CHECK_MS)
                if (_uiState.value.phase != ConnectionPhase.Disconnecting) return
                if (engine.queryState() == false) {
                    markEngineStopped()
                    return
                }
            }
        }
        if (_uiState.value.phase != ConnectionPhase.Disconnecting) return
        engineFailed = false
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Error,
            statusMessage = localized(R.string.hardvpn_msg_previous_not_stopped),
        )
    }

    // Connect requests run in this ViewModel, not in the activity: a rotation or theme change in
    // the middle would cancel them there and leave the button locked for good.

    fun connect(domain: ConfigDomain, replaceCurrent: Boolean = false) {
        stopPing()
        val selected = if (repository.isAutoSelect(domain)) null else repository.selectedGuid(domain)
        request(ConnectTarget(domain.toOwner(), selected)) {
            if (prepareConnection(domain, replaceCurrent)) startWithConsent(isVpnMode(), ::startEngine)
        }
    }

    fun connectWireGuard(profileId: String) {
        stopPing()
        request(ConnectTarget(ConnectionOwner.WireGuard, profileId)) {
            if (prepareWireGuardConnection(profileId)) startWithConsent(true, ::startWireGuard)
        }
    }

    fun connectOpenVpn() {
        stopPing()
        request(ConnectTarget(ConnectionOwner.OpenVpn, _uiState.value.openVpn.selectedServerId)) {
            if (prepareOpenVpnConnection()) startWithConsent(true, ::startOpenVpn)
        }
    }

    /**
     * Accepts a connect tap at any time. The newest tap wins: an attempt or stop that still runs
     * is wound down first, and the screen shows Connecting meanwhile. Requests run one after
     * another, so two tunnels never overlap.
     */
    private fun request(target: ConnectTarget, start: suspend () -> Unit) {
        val now = SystemClock.elapsedRealtime()
        if (!switchPolicy.acceptConnect(target, now, busy = requestJob?.isActive == true || _uiState.value.isBusy)) return
        endAutomatic()
        enqueue(target, start)
    }

    private fun enqueue(target: ConnectTarget, start: suspend () -> Unit) {
        val previous = requestJob
        if (_uiState.value.phase == ConnectionPhase.Connecting) {
            abandonAttempt()
        } else if (previous?.isActive == true) {
            HardVpnConnectionCoordinator.nextOperation()
        }
        _uiState.value = _uiState.value.copy(connectRequested = true, connectTarget = target)
        requestJob = viewModelScope.launch {
            try {
                previous?.join()
                _uiState.first { !it.isBusy }
                if (switchPolicy.isWanted(target)) start()
            } finally {
                // Waiting for Android's VPN question still counts as connecting.
                if (switchPolicy.isWanted(target) && startAfterConsent == null) showRealPhase()
            }
        }
    }

    /**
     * Connects to the best server of all sections and moves on by itself when one fails: Home and
     * Explore by ping, then WireGuard, then OpenVPN. With [last], that server is tried first.
     */
    fun connectAutomatically(last: HomeServer? = null) {
        // A tap on the automatic server may skip the attempt with the last one.
        if (automaticJob?.isActive == true && (last != null || _uiState.value.automatic)) return
        val now = SystemClock.elapsedRealtime()
        if (!switchPolicy.acceptConnect(ConnectTarget(ConnectionOwner.None, last?.id), now, busy = false)) return
        endAutomatic()
        stopPing()
        val previous = requestJob
        if (_uiState.value.phase == ConnectionPhase.Connecting) {
            abandonAttempt()
        } else if (previous?.isActive == true) {
            HardVpnConnectionCoordinator.nextOperation()
        }
        _uiState.value = _uiState.value.copy(
            autoSearching = true,
            automatic = last == null,
            connectRequested = false,
            connectTarget = last?.target(),
        )
        automaticJob = viewModelScope.launch {
            previous?.join()
            _uiState.first { !it.isBusy }
            val found = (last != null && tryServer(last, verify = true)) || connectToBest(failed = last)
            finishAutomatic(found)
        }
    }

    /** Ends a search without touching the tunnel; the caller decides what happens to that. */
    private fun endAutomatic() {
        automaticJob?.cancel()
        automaticJob = null
        holdRecent = false
        if (_uiState.value.autoSearching || _uiState.value.automatic) {
            _uiState.value = _uiState.value.copy(autoSearching = false, automatic = false)
        }
    }

    private fun finishAutomatic(found: Boolean) {
        automaticJob = null
        holdRecent = false
        // The message below stands for the whole search, not the failure of its last server.
        if (!found) clearError()
        _uiState.value = _uiState.value.let {
            it.copy(autoSearching = false, automatic = found && it.automatic)
        }
        if (!found) showBanner(localized(R.string.hardvpn_msg_auto_no_answer), isError = true)
    }

    private suspend fun connectToBest(failed: HomeServer?): Boolean {
        _uiState.value = _uiState.value.copy(automatic = true, connectTarget = null)
        // This app's own traffic goes through these two, which would falsify every test.
        if (_uiState.value.wireGuard.activeProfileId != null) stopWireGuardAndAwait()
        if (_uiState.value.openVpn.activeServerId != null) stopOpenVpnAndAwait()

        val servers = awaitXrayServers().filter { it.guid != failed?.id }
        val now = System.currentTimeMillis()
        val justMeasured = servers.filter {
            it.hasMeasuredPing && AutoSelectPolicy.isFresh(repository.listMeasuredAt(it.domain), now)
        }.sortedBy { it.pingMs }.take(AutoConnectPolicy.MAX_XRAY_ATTEMPTS)
        if (justMeasured.any { tryXray(it, verify = true) }) return true

        val first = AutoConnectPolicy.testGroup(servers - justMeasured.toSet(), AutoConnectPolicy.FIRST_GROUP)
        if (testAndConnect(first)) return true
        val second = AutoConnectPolicy.testGroup(servers - justMeasured.toSet() - first.toSet(), AutoConnectPolicy.SECOND_GROUP)
        if (testAndConnect(second)) return true

        val profiles = _uiState.value.wireGuard.profiles.filter { it.id != failed?.id }
        if (profiles.take(AutoConnectPolicy.MAX_WIREGUARD_ATTEMPTS)
                .any { tryServer(HomeServer(RecentKind.WireGuard, it.id, it.name)) }
        ) return true

        val openVpn = _uiState.value.openVpn
        return openVpn.servers.filter { it.id != failed?.id }
            .sortedWith(compareBy(openVpnOrder(openVpn.pings, openVpn.failedIds)) { it.id })
            .take(AutoConnectPolicy.MAX_OPENVPN_ATTEMPTS)
            .any { tryServer(HomeServer(RecentKind.OpenVpn, it.id, it.name, it.countryCode)) }
    }

    /** On a fresh install the first lists may still be on their way, or their download failed. */
    private suspend fun awaitXrayServers(): List<SafeServer> {
        suspend fun load() = MEASURED_LISTS.flatMap { repository.load(it).servers }
        val servers = load()
        if (servers.isNotEmpty() || MEASURED_LISTS.all { repository.sourceIds(it).isEmpty() } && sourceSync?.isActive != true) {
            return servers
        }
        syncSources(asked = true)
        val others = _uiState.value.let { it.wireGuard.profiles.isNotEmpty() || it.openVpn.servers.isNotEmpty() }
        withTimeoutOrNull(if (others) FIRST_LIST_WITH_OTHERS_MS else FIRST_LIST_TIMEOUT_MS) {
            while (sourceSync?.isActive == true && load().isEmpty()) delay(FIRST_LIST_POLL_MS)
        }
        return load()
    }

    private suspend fun testAndConnect(group: List<SafeServer>): Boolean {
        if (group.isEmpty()) return false
        val delays = quickTest(group.map { it.guid })
        return AutoConnectPolicy.answered(group, delays).take(AutoConnectPolicy.MAX_XRAY_ATTEMPTS)
            .any { tryXray(it, verify = false) }
    }

    /** Ends as soon as the choice is good enough, so the other tests cost no more traffic. */
    private suspend fun quickTest(guids: List<String>): Map<String, Long> = coroutineScope {
        val results = HashMap<String, Long>()
        val run = launch {
            pingRunner.measure(guids, QUICK_TEST_STEP_MS) { results.putAll(it) }?.let(results::putAll)
        }
        withTimeoutOrNull(AUTO_PING_TIMEOUT_MS) {
            while (run.isActive && results.values.none { it > 0L }) delay(QUICK_TEST_STEP_MS)
            withTimeoutOrNull(AutoConnectPolicy.SETTLE_MS) { run.join() }
        }
        run.cancelAndJoin()
        logAutomatic("${results.values.count { it > 0L }} of ${guids.size} answered, ${results.size} reported")
        results
    }

    private suspend fun tryXray(server: SafeServer, verify: Boolean): Boolean {
        val kind = if (server.domain == ConfigDomain.Explore) RecentKind.Explore else RecentKind.Home
        return tryServer(HomeServer(kind, server.guid, server.displayName, server.countryCode, server.pingMs), verify)
    }

    /**
     * One attempt of an automatic connection. Xray reports a tunnel to a dead server as connected
     * too, so with [verify] a latency test through the server runs at the same time.
     */
    private suspend fun tryServer(server: HomeServer, verify: Boolean = false): Boolean = coroutineScope {
        val xray = server.kind == RecentKind.Home || server.kind == RecentKind.Explore
        if (xray && _uiState.value.isConnected && isInUse(server)) return@coroutineScope true
        logAutomatic("trying ${server.kind}, verify=$verify")
        holdRecent = verify && xray
        val answer = if (verify && xray) async { answers(server.id) } else null
        startAutomatic(server)
        // Includes the end of the previous tunnel and Android's VPN question.
        _uiState.first { !it.connectRequested }
        // How long Xray takes to start depends on the phone and not on the server; it has its own limit.
        val limit = if (xray) CONNECT_TIMEOUT_MS + STOP_CONFIRM_TIMEOUT_MS else AUTO_ATTEMPT_TIMEOUT_MS
        withTimeoutOrNull(limit) { _uiState.first { !it.isBusy } }
        if (!_uiState.value.isConnected || !isInUse(server)) {
            logAutomatic("${server.kind} did not connect, phase=${_uiState.value.phase}")
            answer?.cancel()
            if (_uiState.value.phase == ConnectionPhase.Connecting) abandonAttempt()
            _uiState.first { !it.isBusy }
            return@coroutineScope false
        }
        // Without an answer the tunnel stays until a better server replaces it.
        if (answer?.await() == false) {
            logAutomatic("${server.kind} connected but did not answer")
            return@coroutineScope false
        }
        holdRecent = false
        pendingRecent?.let(::recordRecent)
        pendingRecent = null
        true
    }

    /** Release builds keep warnings only, and a test build must show which attempt failed. */
    private fun logAutomatic(message: String) {
        if (BuildConfig.TEST_SERVERS) LogUtil.w(AppConfig.TAG, "Automatic server: $message")
        else LogUtil.i(AppConfig.TAG, "Automatic server: $message")
    }

    private suspend fun answers(guid: String): Boolean = withTimeoutOrNull(AUTO_VERIFY_TIMEOUT_MS) {
        repeat(2) {
            if ((pingRunner.measure(listOf(guid), QUICK_TEST_STEP_MS) {}?.get(guid) ?: 0L) > 0L) return@withTimeoutOrNull true
        }
        false
    } ?: false

    private fun isInUse(server: HomeServer): Boolean = when (server.kind) {
        RecentKind.WireGuard -> _uiState.value.wireGuard.activeProfileId == server.id
        RecentKind.OpenVpn -> _uiState.value.openVpn.activeServerId == server.id
        RecentKind.Home, RecentKind.Explore -> !_uiState.value.tracksInProcessTunnel && engine.selectedGuid() == server.id
    }

    private fun startAutomatic(server: HomeServer) {
        val target = server.target()
        switchPolicy.follow(target)
        enqueue(target) {
            when (server.kind) {
                RecentKind.WireGuard -> if (prepareWireGuardConnection(server.id)) startWithConsent(true, ::startWireGuard)
                RecentKind.OpenVpn -> if (prepareOpenVpnConnection(server.id)) startWithConsent(true, ::startOpenVpn)
                RecentKind.Home, RecentKind.Explore -> {
                    val domain = if (server.kind == RecentKind.Home) ConfigDomain.Home else ConfigDomain.Explore
                    if (prepareConnection(domain, replaceCurrent = true, serverId = server.id)) {
                        startWithConsent(isVpnMode(), ::startEngine)
                    }
                }
            }
        }
    }

    private fun HomeServer.target() = ConnectTarget(
        owner = when (kind) {
            RecentKind.Home -> ConnectionOwner.Home
            RecentKind.Explore -> ConnectionOwner.Explore
            RecentKind.WireGuard -> ConnectionOwner.WireGuard
            RecentKind.OpenVpn -> ConnectionOwner.OpenVpn
        },
        id = id,
    )

    private fun showRealPhase() {
        if (_uiState.value.connectRequested) _uiState.value = _uiState.value.copy(connectRequested = false)
    }

    /** Starts at once, or hands Android's VPN question to the screen through [consentRequest]. */
    private fun startWithConsent(needsConsent: Boolean, start: () -> Unit) {
        // Cancelled or replaced during the preparation, which only checks this after each stop.
        if (!HardVpnConnectionCoordinator.isCurrent(connectionOperation)) {
            connectGuard.set(false)
            return
        }
        val question = try {
            if (needsConsent) VpnService.prepare(app) else null
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HardVPN: VPN permission could not be requested", e)
            onConsentUnavailable()
            return
        }
        if (question == null) {
            start()
        } else {
            startAfterConsent = start
            _consentRequest.value = question
        }
    }

    /** The screen showed the question; it must not appear again after a rotation. */
    fun onConsentShown() {
        _consentRequest.value = null
    }

    fun onConsentResult(granted: Boolean) {
        val start = startAfterConsent
        startAfterConsent = null
        if (granted && start != null) {
            start()
        } else {
            // The question must not come back for the next server.
            endAutomatic()
            cancelPendingConnection()
        }
        showRealPhase()
    }

    /** Some devices ship without Android's VPN dialog. */
    fun onConsentUnavailable() {
        startAfterConsent = null
        _consentRequest.value = null
        endAutomatic()
        cancelPendingConnection()
        showBanner(localized(R.string.hardvpn_msg_service_start_failed), isError = true)
    }

    /** Called after VpnService permission was granted (or when no permission is needed). */
    private fun startEngine() {
        if (_uiState.value.isConnected) {
            connectGuard.set(false)
            return
        }
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connecting,
            statusMessage = null,
        )
        val operation = connectionOperation
        viewModelScope.launch {
            withContext(Dispatchers.IO) { engine.prepareGeoAssets() }
            // Cancelled before the daemon was asked to start: nothing to undo.
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            engineStartUnconfirmed = true
            engineStartCancelledAt = null
            engineFailed = false
            if (!engine.start()) onEngineFailure(null)
        }
        connectTimeoutJob?.cancel()
        connectTimeoutJob = viewModelScope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            if (_uiState.value.phase == ConnectionPhase.Connecting) {
                // The daemon never confirmed the tunnel: report it instead of faking success.
                repository.setAutoPingMeasuredAt(0L)
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_service_no_response),
                )
                connectGuard.set(false)
            }
        }
    }

    private fun cancelPendingConnection() {
        // Permission denied: no service start was requested, so just release the guard.
        HardVpnConnectionCoordinator.nextOperation()
        HardVpnConnectionCoordinator.markIdle()
        connectGuard.set(false)
        if (_uiState.value.phase == ConnectionPhase.Connecting) {
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Disconnected,
                statusMessage = null,
            )
        }
    }

    /** The user's Cancel. It also drops a request that still waits for the previous tunnel. */
    fun cancelConnection() {
        if (!switchPolicy.acceptStop(SystemClock.elapsedRealtime())) return
        endAutomatic()
        showRealPhase()
        abandonAttempt()
        // The failure of an attempt during the search is not the answer to a cancel.
        clearError()
    }

    /**
     * Real cancellation of an in-flight connection attempt: invalidates pending callbacks
     * and asks the daemon to stop, instead of only changing the UI state.
     */
    private fun abandonAttempt() {
        HardVpnConnectionCoordinator.nextOperation()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        if (_uiState.value.phase == ConnectionPhase.Connecting) {
            _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
            // A WireGuard attempt is cancelled through its own backend; the
            // operation invalidation above also stops a late UP result from
            // ever being presented as Connected.
            if (_uiState.value.wireGuard.activeProfileId != null) {
                // Verified teardown: Disconnected is only reported after the
                // backend positively confirms DOWN. On UP/UNKNOWN the error
                // state is kept and ownership is NOT released, so Xray can
                // never start over a possibly-live WireGuard tunnel.
                viewModelScope.launch {
                    if (disconnectAndVerify(wireGuardEngine)) {
                        HardVpnConnectionCoordinator.markIdle()
                        stopWireGuardSessionSupport()
                        _uiState.value = _uiState.value.copy(
                            phase = ConnectionPhase.Disconnected,
                            statusMessage = null,
                            sessionStartedAt = 0L,
                            wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
                        )
                    } else {
                        _uiState.value = _uiState.value.copy(
                            phase = ConnectionPhase.Error,
                            statusMessage = localized(R.string.hardvpn_msg_wg_stop_unconfirmed),
                        )
                    }
                }
            } else if (_uiState.value.openVpn.activeServerId != null) {
                viewModelScope.launch { stopOpenVpnAndAwait() }
            } else {
                if (engineStartUnconfirmed) engineStartCancelledAt = SystemClock.elapsedRealtime()
                viewModelScope.launch { stopEngineAndAwait() }
            }
        }
    }

    fun disconnect() {
        if (_uiState.value.phase == ConnectionPhase.Disconnecting) return
        if (!switchPolicy.acceptStop(SystemClock.elapsedRealtime())) return
        endAutomatic()
        showRealPhase()
        // A WireGuard-owned connection is stopped through the AmneziaWG backend;
        // anything else is the Xray daemon's.
        if (_uiState.value.wireGuard.activeProfileId != null) {
            disconnectWireGuard()
            return
        }
        if (_uiState.value.openVpn.activeServerId != null) {
            HardVpnConnectionCoordinator.nextOperation()
            connectGuard.set(false)
            viewModelScope.launch { stopOpenVpnAndAwait() }
            return
        }
        HardVpnConnectionCoordinator.nextOperation()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        viewModelScope.launch { stopEngineAndAwait() }
    }

    /**
     * Re-checks a displayed connection against the engine that owns it. Events alone are not
     * enough: a killed daemon sends none, which would leave a stale "Connected" on screen.
     */
    fun syncConnectionState() {
        if (connectGuard.get() || _uiState.value.isBusy) return
        if (_uiState.value.wireGuard.activeProfileId != null) {
            if (_uiState.value.isConnected &&
                wireGuardEngine.state() == WireGuardEngine.TunnelState.DOWN
            ) onTunnelDownFromBackend()
            return
        }
        if (_uiState.value.openVpn.activeServerId != null) {
            if (_uiState.value.isConnected &&
                openVpnEngine.state() == WireGuardEngine.TunnelState.DOWN
            ) onOpenVpnDownFromBackend()
            return
        }
        // Keep an error message readable; the next connect or stop re-checks the daemon anyway.
        if (_uiState.value.phase == ConnectionPhase.Error) return
        val operation = HardVpnConnectionCoordinator.currentOperation()
        viewModelScope.launch {
            val handled = engine.queryState()
            // A running daemon answers with its own Running or NotRunning event.
            if (handled == false && HardVpnConnectionCoordinator.isCurrent(operation) &&
                _uiState.value.isConnected
            ) onEngineStopped()
        }
    }

    fun clearError() {
        if (_uiState.value.phase == ConnectionPhase.Error) {
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Disconnected,
                statusMessage = null,
            )
        }
    }

    fun isVpnMode(): Boolean = engine.isVpnMode()

    /**
     * Bounded auto-select: a recent measurement first, otherwise one small real-ping batch
     * across all sources. Never pings every server and never invents a latency value.
     */
    private suspend fun resolveAutoServer(domain: ConfigDomain, operation: Long): SafeServer? {
        // On a fresh install the first list may still be on its way, or its download failed.
        if (repository.eligibleServers(domain).isEmpty()) syncSources(asked = true)
        var listWait = 0L
        while (sourceSync?.isActive == true && listWait < FIRST_LIST_TIMEOUT_MS &&
            HardVpnConnectionCoordinator.isCurrent(operation) && repository.eligibleServers(domain).isEmpty()
        ) {
            delay(FIRST_LIST_POLL_MS)
            listWait += FIRST_LIST_POLL_MS
        }
        if (!HardVpnConnectionCoordinator.isCurrent(operation)) return null
        val measuredAt = if (domain == ConfigDomain.Home) repository.autoPingMeasuredAt() else repository.listMeasuredAt(domain)
        if (AutoSelectPolicy.isFresh(measuredAt, System.currentTimeMillis())) {
            repository.fastestMeasured(domain)?.let { return it }
        }
        val candidates = AutoSelectPolicy.pickCandidates(
            repository.eligibleServers(domain), MAX_AUTO_PING_SERVERS
        )
        if (candidates.isEmpty()) return null

        val guids = candidates.map { it.guid }
        val earlier = repository.testDelays(guids)
        repository.clearPings(guids)
        engine.startPingBatch(guids)

        var delays = emptyMap<String, Long>()
        var waited = 0L
        var firstAnswerAt: Long? = null
        while (waited < AUTO_PING_TIMEOUT_MS && HardVpnConnectionCoordinator.isCurrent(operation)) {
            delay(AUTO_PING_POLL_MS)
            waited += AUTO_PING_POLL_MS
            delays = repository.testDelays(guids)
            if (firstAnswerAt == null && delays.values.any { it > 0L }) firstAnswerAt = waited
            if (AutoSelectPolicy.isComplete(delays.values, firstAnswerAt?.let { waited - it })) break
        }
        // A complete batch ends by itself.
        if (delays.size < guids.size || delays.values.any { it == 0L }) engine.cancelPing()
        repository.restorePings(earlier)
        loadDomain(domain)

        val best = candidates
            .filter { (delays[it.guid] ?: 0L) > 0L }
            .minByOrNull { delays.getValue(it.guid) }
            ?: return null
        if (domain == ConfigDomain.Home) repository.setAutoPingMeasuredAt(System.currentTimeMillis())
        return best.copy(pingMs = delays.getValue(best.guid))
    }

    // ------------------------------------------------------------------
    // Traffic
    // ------------------------------------------------------------------

    private fun resetTrafficBaseline() {
        lastTrafficUplink = 0L
        lastTrafficDownlink = 0L
        lastTrafficSampleAt = 0L
        lastTrafficRequestAt = 0L
    }

    /** Requests one traffic sample; throttled so the daemon is never flooded. */
    fun sampleTraffic() {
        if (_uiState.value.phase != ConnectionPhase.Connected) return
        val now = System.currentTimeMillis()
        if (now - lastTrafficRequestAt < TRAFFIC_SAMPLE_INTERVAL_MS) return
        lastTrafficRequestAt = now
        if (_uiState.value.wireGuard.activeProfileId != null) {
            // During a WireGuard session the Xray daemon is not running: the real
            // counters come from the tunnel's own UAPI (awgGetConfig), never from
            // a daemon that cannot answer.
            viewModelScope.launch {
                val totals = withContext(Dispatchers.IO) { wireGuardEngine.statistics() }
                // Uplink is what the device sends (tx), downlink what it receives (rx).
                onTrafficSample(totals.tx, totals.rx)
                if (_uiState.value.isConnected &&
                    wireGuardResponse.onSample(totals.rx, totals.tx, SystemClock.elapsedRealtime())
                ) showBanner(localized(R.string.wg_server_not_responding), isError = true)
            }
            return
        }
        if (_uiState.value.openVpn.activeServerId != null) {
            openVpnEngine.traffic()?.let { (received, sent) -> onTrafficSample(sent, received) }
            return
        }
        engine.requestTraffic()
    }

    /** Re-issues a traffic sample immediately, used right after a connect. */
    fun forceTrafficSample() {
        lastTrafficRequestAt = 0L
        sampleTraffic()
    }

    private fun onTrafficSample(uplink: Long, downlink: Long) {
        val now = System.currentTimeMillis()
        if (_uiState.value.phase != ConnectionPhase.Connected) {
            lastTrafficUplink = uplink
            lastTrafficDownlink = downlink
            lastTrafficSampleAt = now
            return
        }
        if (uplink < lastTrafficUplink || downlink < lastTrafficDownlink) {
            // The daemon restarted its counters; start a fresh baseline instead of a negative rate.
            lastTrafficUplink = uplink
            lastTrafficDownlink = downlink
            lastTrafficSampleAt = now
            _uiState.value = _uiState.value.copy(
                totalUpload = uplink,
                totalDownload = downlink,
                uploadSpeed = 0L,
                downloadSpeed = 0L,
            )
            return
        }
        val elapsed = max(now - lastTrafficSampleAt, 250L)
        val upSpeed = (uplink - lastTrafficUplink) * 1000L / elapsed
        val downSpeed = (downlink - lastTrafficDownlink) * 1000L / elapsed
        lastTrafficUplink = uplink
        lastTrafficDownlink = downlink
        lastTrafficSampleAt = now
        _uiState.value = _uiState.value.copy(
            totalUpload = uplink,
            totalDownload = downlink,
            uploadSpeed = upSpeed,
            downloadSpeed = downSpeed,
        )
    }

    // ------------------------------------------------------------------
    // Data loading
    // ------------------------------------------------------------------

    fun refreshAll() {
        loadDomain(ConfigDomain.Home)
        loadDomain(ConfigDomain.Explore)
        refreshActiveServer()
        _uiState.value = _uiState.value.copy(
            selectedHome = repository.selectedGuid(ConfigDomain.Home),
            selectedExplore = repository.selectedGuid(ConfigDomain.Explore),
            selectedManual = repository.selectedGuid(ConfigDomain.Manual),
            autoSelect = repository.isAutoSelect(ConfigDomain.Home),
            activeDomain = repository.activeDomain(),
            recents = repository.recentServers(),
            homeChosen = repository.isHomeChosen(),
        )
        if (!initialized) {
            initialized = true
            refreshWireGuard()
        }
    }

    private fun loadDomain(domain: ConfigDomain) {
        _uiState.value = when (domain) {
            ConfigDomain.Home -> _uiState.value.copy(homeLoading = true)
            ConfigDomain.Explore -> _uiState.value.copy(exploreLoading = true)
            ConfigDomain.Manual -> _uiState.value
        }
        viewModelScope.launch {
            val snapshot = repository.load(domain)
            _uiState.value = when (domain) {
                ConfigDomain.Home -> _uiState.value.copy(
                    home = snapshot,
                    selectedHome = repository.selectedGuid(domain),
                    homeLoading = false,
                )
                ConfigDomain.Explore -> _uiState.value.copy(
                    explore = snapshot,
                    selectedExplore = repository.selectedGuid(domain),
                    exploreLoading = false,
                )
                ConfigDomain.Manual -> _uiState.value
            }
        }
    }

    private fun refreshActiveServer() {
        val guid = engine.selectedGuid()
        val domain = repository.activeDomain()
        val ping = guid?.let { repository.persistedPing(it) }
        _uiState.value = _uiState.value.copy(
            // Automatic selection may have just chosen another server.
            selectedHome = repository.selectedGuid(ConfigDomain.Home),
            selectedExplore = repository.selectedGuid(ConfigDomain.Explore),
            activeDomain = domain,
            activeServerName = repository.activeServerLabel(),
            activeServerCountryCode = repository.activeServerCountryCode(),
            activeServerLocation = countryDisplayName(repository.activeServerCountryCode()).orEmpty(),
            activeServerPing = ping,
            activeSourceLabel = when (domain) {
                ConfigDomain.Home -> localized(R.string.hardvpn_msg_label_home)
                ConfigDomain.Explore -> "ExploreVPN"
                ConfigDomain.Manual -> localized(R.string.hardvpn_msg_label_manual)
            },
        )
    }

    // ------------------------------------------------------------------
    // Selection
    // ------------------------------------------------------------------

    fun selectServer(domain: ConfigDomain, guid: String) {
        val state = _uiState.value
        // Home and Explore share the Xray engine, so its connection follows either choice.
        val ownsConnection = !state.tracksInProcessTunnel &&
                (state.isConnected || state.phase == ConnectionPhase.Connecting || state.connectRequested)
        val changed = engine.selectedGuid() != guid
        applySelection(domain, guid)
        when {
            // Choosing another server while connected is the switch itself.
            ownsConnection && changed -> connect(domain, replaceCurrent = true)
            !ownsConnection && state.isConnected -> showBanner(localized(R.string.hardvpn_msg_selected_reconnect))
        }
    }

    /** Selects a recent server for the connection requested right after this call. */
    fun selectRecent(server: HomeServer) {
        when (server.kind) {
            RecentKind.Home -> applySelection(ConfigDomain.Home, server.id)
            RecentKind.Explore -> applySelection(ConfigDomain.Explore, server.id)
            RecentKind.OpenVpn -> {
                openVpnRepository.selectServer(server.id)
                updateOpenVpn { it.copy(selectedServerId = server.id) }
            }

            RecentKind.WireGuard -> Unit
        }
    }

    private fun recordRecent(entry: RecentEntry) {
        setHomeChosen(false)
        val updated = addRecent(_uiState.value.recents, entry)
        if (updated == _uiState.value.recents) return
        repository.storeRecentServers(updated)
        _uiState.value = _uiState.value.copy(recents = updated)
    }

    private fun setHomeChosen(chosen: Boolean) {
        if (_uiState.value.homeChosen == chosen) return
        repository.setHomeChosen(chosen)
        _uiState.value = _uiState.value.copy(homeChosen = chosen)
    }

    private fun applySelection(domain: ConfigDomain, guid: String) {
        repository.selectServer(guid, domain)
        if (domain == ConfigDomain.Home) {
            repository.setAutoSelect(false)
            setHomeChosen(true)
        }
        _uiState.value = _uiState.value.copy(
            selectedHome = repository.selectedGuid(ConfigDomain.Home),
            selectedExplore = repository.selectedGuid(ConfigDomain.Explore),
            selectedManual = repository.selectedGuid(ConfigDomain.Manual),
            autoSelect = repository.isAutoSelect(ConfigDomain.Home),
        )
        refreshActiveServer()
    }

    fun setAutoSelect(enabled: Boolean) {
        repository.setAutoSelect(enabled)
        _uiState.value = _uiState.value.copy(autoSelect = enabled)
    }

    fun selectAutoMode() {
        repository.setAutoSelect(true)
        setHomeChosen(true)
        _uiState.value = _uiState.value.copy(autoSelect = true)
        refreshActiveServer()
    }

    // ------------------------------------------------------------------
    // Sources
    // ------------------------------------------------------------------

    fun refreshDomain(domain: ConfigDomain) {
        if (_uiState.value.refreshing) return
        stopPing()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            val report = repository.refresh(domain, route = updateRoute())
            _uiState.value = _uiState.value.copy(refreshing = false)
            refreshAll()
            showBanner(
                when {
                    report.nothingConfigured ->
                        if (domain == ConfigDomain.Explore) {
                            localized(R.string.hardvpn_msg_no_explore_source)
                        } else {
                            localized(R.string.hardvpn_msg_no_home_source)
                        }

                    report.updatedSources == 0 && report.failedSources > 0 ->
                        localized(R.string.hardvpn_msg_refresh_failed)

                    report.failedSources > 0 ->
                        localized(R.string.hardvpn_msg_sources_partly_updated, report.updatedSources, report.failedSources)

                    else -> localized(R.string.hardvpn_msg_sources_updated, report.updatedSources)
                },
                isError = report.nothingConfigured || (report.updatedSources == 0 && report.failedSources > 0),
            )
        }
    }

    /** Refreshes one source of [domain]; other sources keep their last-known-good data. */
    fun refreshSource(domain: ConfigDomain, sourceId: String) {
        if (_uiState.value.refreshing) return
        stopPing()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            val report = repository.refresh(domain, sourceId, updateRoute())
            _uiState.value = _uiState.value.copy(refreshing = false)
            refreshAll()
            showBanner(
                when {
                    report.updatedSources == 0 && report.failedSources > 0 ->
                        localized(R.string.hardvpn_msg_refresh_failed)

                    report.failedSources > 0 ->
                        localized(R.string.hardvpn_msg_sources_partly_updated, report.updatedSources, report.failedSources)

                    else -> localized(R.string.hardvpn_msg_sources_updated, report.updatedSources)
                },
                isError = report.updatedSources == 0 && report.failedSources > 0,
            )
        }
    }

    fun addSource(domain: ConfigDomain, name: String, url: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            when (val result = repository.addSource(domain, name, url)) {
                is HardVpnRepository.AddSourceResult.Rejected -> {
                    _uiState.value = _uiState.value.copy(refreshing = false)
                    showBanner(result.reason, isError = true)
                }

                is HardVpnRepository.AddSourceResult.Added -> {
                    _uiState.value = _uiState.value.copy(refreshing = false)
                    refreshAll()
                    val count = repository.load(domain).sources
                        .firstOrNull { it.id == result.sourceId }?.serverCount ?: 0
                    showBanner(
                        if (count > 0) {
                            localized(R.string.hardvpn_msg_source_added, count)
                        } else {
                            localized(R.string.hardvpn_msg_source_empty)
                        },
                        isError = count == 0,
                    )
                }
            }
        }
    }

    fun renameSource(domain: ConfigDomain, sourceId: String, newName: String) {
        repository.renameSource(domain, sourceId, newName)
        refreshAll()
    }

    fun removeSource(domain: ConfigDomain, sourceId: String) {
        repository.removeSource(domain, sourceId)
        refreshAll()
        showBanner(localized(R.string.hardvpn_msg_source_removed))
    }

    // ------------------------------------------------------------------
    // Ping
    // ------------------------------------------------------------------

    /** The lightning button of a list: measure now and sort by the result. */
    fun pingDomain(domain: ConfigDomain) {
        val state = _uiState.value
        if (state.ping.domain == domain || state.isBusy || state.connectRequested) return
        when (NetworkPath.current(app)) {
            NetworkPath.Tunnel -> showBanner(localized(R.string.hardvpn_msg_ping_disconnect_first), isError = true)
            NetworkPath.Offline -> showBanner(localized(R.string.hardvpn_msg_ping_offline), isError = true)
            NetworkPath.Direct -> startPing(domain, asked = true)
        }
    }

    /** Reported by the screen; a configuration change does not count as leaving. */
    fun onScreenVisible(visible: Boolean) {
        if (visible && !screenVisible.value) {
            // The daily update runs in another process, so its result is read here.
            MEASURED_LISTS.forEach(::loadDomain)
        }
        screenVisible.value = visible
        if (!visible) {
            stopPing()
            cancelOpenVpnPing()
        }
    }

    /** Measures Home and Explore every few hours while the app is open, and new lists once. */
    private fun keepListsMeasured() {
        viewModelScope.launch {
            combine(screenVisible, uiState) { visible, state -> visible && state.allowsAutoPing }
                .distinctUntilChanged()
                .collectLatest { allowed ->
                    if (!allowed) return@collectLatest
                    delay(PingSchedule.SETTLE_MS)
                    while (true) {
                        pingJob?.join()
                        val state = _uiState.value
                        val due = MEASURED_LISTS.firstOrNull { isListDue(it, state.serversOf(it)) }
                        if (due != null && NetworkPath.current(app) == NetworkPath.Direct) {
                            startPing(due, asked = false).join()
                            delay(PING_BATCH_GAP_MS)
                        } else {
                            withTimeoutOrNull(PING_CHECK_MS) {
                                uiState.first { now -> MEASURED_LISTS.any { now.serversOf(it) !== state.serversOf(it) } }
                            }
                        }
                    }
                }
        }
    }

    private fun isListDue(domain: ConfigDomain, servers: List<SafeServer>): Boolean {
        if (servers.isEmpty()) return false
        if (PingSchedule.isDue(repository.listMeasuredAt(domain), System.currentTimeMillis())) return true
        return servers.first().guid !in measuredIds[domain].orEmpty() && servers.none { it.hasMeasuredPing }
    }

    private fun startPing(domain: ConfigDomain, asked: Boolean): Job {
        val previous = pingJob?.takeIf { it.isActive }
        stopPing()
        return viewModelScope.launch {
            if (previous != null) {
                previous.join()
                delay(PING_BATCH_GAP_MS)
            }
            measureList(domain, asked)
        }.also { pingJob = it }
    }

    /** Synchronous, so the tests have ended before a connection attempt starts its own. */
    private fun stopPing() {
        pingRunner.stop()
        pingJob?.cancel()
    }

    private suspend fun measureList(domain: ConfigDomain, asked: Boolean) {
        val servers = repository.load(domain).servers
        if (servers.isEmpty()) {
            if (asked) showBanner(localized(R.string.hardvpn_msg_ping_nothing), isError = true)
            return
        }
        val limit = if (asked) MAX_LIST_SERVERS else MAX_AUTO_LIST_SERVERS
        val guids = withContext(Dispatchers.Default) { PingSchedule.pick(servers, limit).map { it.guid } }
        updatePing { it.copy(domain = domain, progress = 0f, live = emptyMap()) }
        measuredIds[domain] = servers.mapTo(HashSet(servers.size)) { it.guid }
        // Holds when this run is interrupted, so it does not start over a moment later.
        val retryMark = PingSchedule.retryMark(repository.listMeasuredAt(domain), System.currentTimeMillis())
        repository.setListMeasuredAt(domain, retryMark)
        try {
            val results = pingRunner.measure(guids) { results ->
                updatePing { it.copy(progress = results.size.toFloat() / guids.size, live = results) }
            }
            val now = System.currentTimeMillis()
            val answered = results?.values.orEmpty().any { it > 0L }
            if (answered) repository.setListMeasuredAt(domain, now)
            if (results != null && answered) {
                // A value from an earlier run must not outrank one that was measured now.
                repository.clearPings(servers.filter { it.hasMeasuredPing && it.guid !in results }.map { it.guid })
                if (domain == ConfigDomain.Home) repository.setAutoPingMeasuredAt(now)
            }
            val snapshot = repository.load(domain)
            _uiState.value = _uiState.value.let { state ->
                val runs = state.ping.userRuns
                val ping = state.ping.copy(
                    domain = null,
                    userRuns = if (asked) runs + (domain to (runs[domain] ?: 0) + 1) else runs,
                )
                if (domain == ConfigDomain.Home) state.copy(home = snapshot, ping = ping)
                else state.copy(explore = snapshot, ping = ping)
            }
            refreshActiveServer()
            if (asked && results != null && !answered) showBanner(localized(R.string.hardvpn_msg_ping_no_answer), isError = true)
        } finally {
            updatePing { it.copy(domain = null) }
        }
    }

    private fun updatePing(change: (PingUiState) -> PingUiState) {
        _uiState.value = _uiState.value.copy(ping = change(_uiState.value.ping))
    }

    // ------------------------------------------------------------------
    // WireGuard (AmneziaWG)
    // ------------------------------------------------------------------

    fun refreshWireGuard() {
        _uiState.value = _uiState.value.copy(
            wireGuard = _uiState.value.wireGuard.copy(
                profiles = withWireGuardNames(repository.wireGuardProfiles(), localized(R.string.wg_ui_profile_name)),
            )
        )
    }

    /**
     * Session support for a confirmed-UP WireGuard tunnel: persists the profile
     * id (so a relaunch can adopt a still-running tunnel honestly) and holds the
     * foreground session notification. Always paired with
     * [stopWireGuardSessionSupport].
     */
    private fun startWireGuardSessionSupport(profileId: String) {
        repository.setWireGuardActiveProfileId(profileId)
        WireGuardSessionService.start(app)
    }

    /** Tears down session support on every confirmed-down path; idempotent. */
    private fun stopWireGuardSessionSupport() {
        repository.setWireGuardActiveProfileId(null)
        WireGuardSessionService.stop(app)
    }

    /**
     * Imports a manually supplied AmneziaWG/WireGuard configuration. The text is first
     * structurally summarized, then validated by the genuine AmneziaWG parser; only a
     * configuration the real engine accepts is stored. The UI receives just the profile
     * projection (name + metadata) — never the configuration contents.
     */
    fun importWireGuardConfig(name: String, configText: String) {
        if (_uiState.value.wireGuard.importing) return
        val summary = WireGuardConfigSupport.summarize(configText)
        if (summary.error != null) {
            showBanner(summary.error, isError = true)
            return
        }
        _uiState.value = _uiState.value.copy(
            wireGuard = _uiState.value.wireGuard.copy(importing = true)
        )
        viewModelScope.launch {
            val valid = withContext(Dispatchers.IO) {
                runCatching { wireGuardEngine.parse(configText) }.isSuccess
            }
            if (!valid) {
                _uiState.value = _uiState.value.copy(
                    wireGuard = _uiState.value.wireGuard.copy(importing = false)
                )
                showBanner(localized(R.string.hardvpn_msg_wg_rejected), isError = true)
                return@launch
            }
            val saved = withContext(Dispatchers.IO) {
                repository.saveWireGuardProfile(name, configText, summary)
            }
            _uiState.value = _uiState.value.copy(
                wireGuard = _uiState.value.wireGuard.copy(importing = false)
            )
            refreshWireGuard()
            showBanner(
                saved.error ?: localized(R.string.hardvpn_msg_wg_imported),
                isError = saved.profile == null,
            )
        }
    }

    fun deleteWireGuardProfile(profileId: String) {
        if (_uiState.value.wireGuard.activeProfileId == profileId && _uiState.value.isConnected) {
            showBanner(localized(R.string.hardvpn_msg_wg_disconnect_first), isError = true)
            return
        }
        repository.removeWireGuardProfile(profileId)
        refreshWireGuard()
        showBanner(localized(R.string.hardvpn_msg_wg_deleted))
    }

    /**
     * Pre-connect gate for WireGuard, mirroring [prepareConnection]: refuses while another
     * operation is in flight, and fully stops a running Xray connection (confirmed by the
     * daemon) before the AmneziaWG tunnel may take over the Android VPN slot.
     */
    private suspend fun prepareWireGuardConnection(profileId: String): Boolean {
        if (connectGuard.get() || _uiState.value.isBusy) return false
        if (_uiState.value.isConnected && _uiState.value.wireGuard.activeProfileId == profileId) return false
        connectGuard.set(true)
        // Taken before the first wait: a cancel or a newer tap during it must end this request.
        val operation = HardVpnConnectionCoordinator.nextOperation()
        connectionOperation = operation
        // Checked before anything is stopped, so a missing profile never costs a connection.
        val exists = withContext(Dispatchers.IO) { repository.wireGuardConfigText(profileId) } != null
        if (!isStillWanted(operation)) return false
        if (!exists) {
            connectGuard.set(false)
            showBanner(localized(R.string.hardvpn_msg_wg_missing), isError = true)
            return false
        }
        HardVpnConnectionCoordinator.markPending(ConnectionOwner.WireGuard)

        // Another WireGuard profile must be confirmed stopped first. Left to the backend, the
        // switch reports DOWN for the old tunnel, which reads as a failure of the new one.
        if (wireGuardEngine.state() != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.wireGuard.activeProfileId != null
        ) {
            stopWireGuardAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (openVpnEngine.state() != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.openVpn.activeServerId != null
        ) {
            stopOpenVpnAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (mayEngineBeRunning()) {
            stopEngineAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
            // The confirmed stop released both; this request still needs them.
            connectGuard.set(true)
            HardVpnConnectionCoordinator.markPending(ConnectionOwner.WireGuard)
        }
        pendingWireGuardProfileId = profileId
        return true
    }

    /** Called after VpnService permission was granted (or when none was needed). */
    private fun startWireGuard() {
        val profileId = pendingWireGuardProfileId
        if (profileId == null) {
            connectGuard.set(false)
            return
        }
        val operation = connectionOperation
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connecting,
            statusMessage = null,
            wireGuard = _uiState.value.wireGuard.copy(activeProfileId = profileId),
        )
        // Stored before the start: if this screen closes meanwhile, the next one can still
        // attribute the tunnel to its profile instead of tearing it down.
        repository.setWireGuardActiveProfileId(profileId)
        viewModelScope.launch {
            // Explicit result type: connect() returns WireGuardEngine.TunnelState,
            // so inference never depends on the AmneziaWG AAR's enum types.
            val result: Result<WireGuardEngine.TunnelState> = withContext(Dispatchers.IO) {
                runCatching {
                    val text = repository.wireGuardConfigText(profileId)
                        ?: throw IllegalStateException("profile missing")
                    wireGuardEngine.connect(text) {
                        HardVpnConnectionCoordinator.isCurrent(operation)
                    }
                }
            }
            // State UP only means the TUN and Go device were created — an accepted
            // start request, not a connection.
            val established = result.isSuccess && result.getOrNull() == WireGuardEngine.TunnelState.UP
            // Superseded or cancelled: the engine already reverted this start, and whoever
            // superseded it owns the state. Disconnecting here could hit a newer tunnel.
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            connectGuard.set(false)
            if (!established) {
                HardVpnConnectionCoordinator.markIdle()
                stopWireGuardSessionSupport()
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_wg_start_failed),
                    wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
                )
                return@launch
            }
            // The TUN exists from here on, handshake or not: the tunnel owns the
            // VPN slot, so ownership and session support are claimed now.
            HardVpnConnectionCoordinator.markActive(ConnectionOwner.WireGuard)
            startWireGuardSessionSupport(profileId)
            val configText = repository.wireGuardConfigText(profileId)
            val keepaliveConfigured = configText != null && withContext(Dispatchers.IO) {
                runCatching { wireGuardEngine.hasPersistentKeepalive(configText) }.getOrDefault(false)
            }
            if (keepaliveConfigured) {
                // A positive PersistentKeepalive makes the engine initiate a
                // handshake by itself (amnezia-go device.go upLocked), so silence
                // past the bound is a failure of this session.
                enforceHandshakeBound(operation)
            } else {
                // Without keepalive an idle valid tunnel never initiates: wait
                // unbounded — Connecting until a real handshake, never torn down.
                watchFirstHandshake(operation)
            }
        }
    }

    /**
     * Bounded first-handshake wait for sessions where a positive
     * PersistentKeepalive guarantees the engine initiates on its own: no
     * handshake within [WG_HANDSHAKE_TIMEOUT_MS] tears the tunnel down and
     * reports a distinct error. Connected is only ever set after a real
     * handshake; superseding operations (cancel, new connect, backend DOWN)
     * abort the result without writing state.
     */
    private fun enforceHandshakeBound(operation: Long) {
        viewModelScope.launch {
            val handshaked = withContext(Dispatchers.IO) {
                wireGuardEngine.awaitFirstHandshake(WG_HANDSHAKE_TIMEOUT_MS)
            }
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            if (handshaked) {
                markWireGuardHandshakeConfirmed()
                return@launch
            }
            // The engine was allowed to initiate and never got an answer:
            // clean up instead of leaving an invisible TUN behind.
            _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
            val stopped = disconnectAndVerify(wireGuardEngine)
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            if (!stopped) {
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_wg_stop_unconfirmed),
                )
                return@launch
            }
            HardVpnConnectionCoordinator.markIdle()
            stopWireGuardSessionSupport()
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Error,
                statusMessage = localized(R.string.hardvpn_msg_wg_no_handshake),
                wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
            )
        }
    }

    /**
     * Unbounded first-handshake watch for sessions without PersistentKeepalive.
     *
     * Pinned amnezia-go evidence: `device/device.go` `upLocked()` starts every
     * peer but only calls `SendKeepalive()` when `persistentKeepaliveInterval`
     * is non-zero, and `device/peer.go` `Start()` transmits nothing — so an
     * idle tunnel legitimately has `last_handshake_time_sec = 0` forever.
     * This stays Connecting ("Waiting for first handshake"), polls the engine's
     * UAPI, flips to Connected the moment a handshake is real (first outbound
     * traffic or a later keepalive), follows the backend's own DOWN event, and
     * never tears the tunnel down. The toggle remains available throughout
     * (phase Connecting routes to cancelConnection).
     */
    private fun watchFirstHandshake(operation: Long) {
        viewModelScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            var silenceReported = false
            while (HardVpnConnectionCoordinator.isCurrent(operation) &&
                _uiState.value.phase == ConnectionPhase.Connecting
            ) {
                val handshake = withContext(Dispatchers.IO) { wireGuardEngine.lastHandshakeSeconds() }
                if (handshake > 0L) {
                    if (HardVpnConnectionCoordinator.isCurrent(operation) &&
                        _uiState.value.phase == ConnectionPhase.Connecting
                    ) {
                        markWireGuardHandshakeConfirmed()
                    }
                    return@launch
                }
                val state = withContext(Dispatchers.IO) { wireGuardEngine.state() }
                if (state == WireGuardEngine.TunnelState.DOWN) {
                    // The backend reports the tunnel gone: its state-change event
                    // (or this fallback) owns the transition — never keep waiting.
                    if (HardVpnConnectionCoordinator.isCurrent(operation) &&
                        _uiState.value.phase == ConnectionPhase.Connecting
                    ) {
                        onTunnelDownFromBackend()
                    }
                    return@launch
                }
                // The tunnel stays, but an endless wait without a reason reads as a frozen app.
                if (!silenceReported && SystemClock.elapsedRealtime() - startedAt >= WG_HANDSHAKE_TIMEOUT_MS &&
                    HardVpnConnectionCoordinator.isCurrent(operation) &&
                    _uiState.value.phase == ConnectionPhase.Connecting
                ) {
                    silenceReported = true
                    _uiState.value = _uiState.value.copy(statusMessage = localized(R.string.hardvpn_msg_wg_no_handshake))
                }
                delay(WG_HANDSHAKE_POLL_MS)
            }
        }
    }

    private fun markWireGuardHandshakeConfirmed() {
        wireGuardResponse = TunnelResponseMonitor()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connected,
            statusMessage = null,
            sessionStartedAt = System.currentTimeMillis(),
        )
        val wireGuard = _uiState.value.wireGuard
        wireGuard.profiles.firstOrNull { it.id == wireGuard.activeProfileId }
            ?.let { recordRecent(RecentEntry(RecentKind.WireGuard, it.id, it.name)) }
    }

    fun disconnectWireGuard() {
        if (_uiState.value.phase == ConnectionPhase.Disconnecting) return
        HardVpnConnectionCoordinator.nextOperation()
        connectGuard.set(false)
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        viewModelScope.launch {
            if (disconnectAndVerify(wireGuardEngine)) {
                HardVpnConnectionCoordinator.markIdle()
                stopWireGuardSessionSupport()
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Disconnected,
                    statusMessage = null,
                    sessionStartedAt = 0L,
                    wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
                )
            } else {
                // Still UP, or state UNKNOWN: keep the profile marked active and
                // keep ownership; never claim Disconnected without confirmation.
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_wg_stop_unconfirmed),
                )
            }
        }
    }

    /**
     * Requests a disconnect of [tunnel] on IO and polls the backend until it
     * positively reports DOWN. Returns false on UP or UNKNOWN at the deadline:
     * a failed state query is never treated as proof the tunnel stopped.
     */
    private suspend fun disconnectAndVerify(tunnel: ExclusiveTunnel): Boolean {
        // Not awaited directly: it blocks behind a running transition, and the button must come
        // back within the time limit even then.
        val request = viewModelScope.launch(Dispatchers.IO) { runCatching { tunnel.disconnect() } }
        var waited = 0L
        while (true) {
            val state = withContext(Dispatchers.IO) { tunnel.state() }
            if (request.isCompleted && state == WireGuardEngine.TunnelState.DOWN) return true
            if (waited >= STOP_CONFIRM_TIMEOUT_MS) return false
            delay(STOP_CONFIRM_POLL_MS)
            waited += STOP_CONFIRM_POLL_MS
        }
    }

    /** Stops a running WireGuard tunnel; only a positively confirmed DOWN lets callers proceed. */
    private suspend fun stopWireGuardAndAwait() {
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        if (disconnectAndVerify(wireGuardEngine)) {
            HardVpnConnectionCoordinator.markIdle()
            stopWireGuardSessionSupport()
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Disconnected,
                sessionStartedAt = 0L,
                wireGuard = _uiState.value.wireGuard.copy(activeProfileId = null),
            )
        } else {
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Error,
                statusMessage = localized(R.string.hardvpn_msg_previous_not_stopped),
            )
        }
    }

    // ------------------------------------------------------------------
    // OpenVPN
    // ------------------------------------------------------------------

    private fun updateOpenVpn(change: (OpenVpnUiState) -> OpenVpnUiState) {
        _uiState.value = _uiState.value.copy(openVpn = change(_uiState.value.openVpn))
    }

    private fun loadOpenVpn(refreshIfEmpty: Boolean = false) {
        viewModelScope.launch {
            val servers = openVpnRepository.servers()
            val stored = withContext(Dispatchers.IO) { openVpnRepository.storedPings() }
            updateOpenVpn {
                it.copy(
                    servers = servers,
                    pings = if (it.pingRunning) it.pings else stored,
                    selectedServerId = openVpnRepository.selectedServerId()
                        ?.takeIf { id -> servers.any { server -> server.id == id } }
                        ?: servers.firstOrNull()?.id,
                    failedIds = openVpnRepository.failedServerIds(),
                    lastUpdatedAt = openVpnRepository.lastUpdatedAt(),
                    oldestUpdateAt = openVpnRepository.oldestUpdateAt(),
                    loading = false,
                )
            }
            if (refreshIfEmpty && servers.isEmpty() && openVpnRepository.sources.isNotEmpty()) refreshOpenVpn(automatic = true)
        }
    }

    private fun refreshOpenVpnIfDue() {
        val route = updateRoute() ?: return
        val hasServers = _uiState.value.openVpn.servers.isNotEmpty()
        if (openVpnRepository.hasDueList(route, hasServers)) refreshOpenVpn(automatic = true)
    }

    /** @param automatic the user did not ask, so only the OpenVPN section shows the outcome */
    fun refreshOpenVpn(automatic: Boolean = false) {
        if (_uiState.value.openVpn.refreshing) return
        if (openVpnRepository.sources.isEmpty()) {
            showBanner(localized(R.string.hardvpn_ovpn_no_sources), isError = true)
            return
        }
        updateOpenVpn { it.copy(refreshing = true) }
        viewModelScope.launch {
            // An empty section asks for every list, also one that was empty when it was downloaded.
            val dueOnly = automatic && _uiState.value.openVpn.servers.isNotEmpty()
            val report = openVpnRepository.refresh(updateRoute(), dueOnly)
            val updated = report.updatedSources > 0
            updateOpenVpn {
                it.copy(refreshing = false, refreshFailed = if (updated) false else it.refreshFailed || report.failedSources > 0)
            }
            loadOpenVpn()
            if (automatic) return@launch
            showBanner(
                localized(
                    if (updated) R.string.hardvpn_ovpn_list_updated
                    else R.string.hardvpn_ovpn_list_failed
                ),
                isError = !updated,
            )
        }
    }

    /** The user asked for a test, so a reason not to run is shown and false is returned. */
    fun pingOpenVpn(): Boolean {
        val allowed = mayMeasureOpenVpn()
        if (allowed) startOpenVpnPing()
        else showBanner(localized(R.string.hardvpn_ovpn_ping_disconnect_first), isError = true)
        return allowed
    }

    /** Called regularly while the OpenVPN section is visible; tests only when one is due. */
    fun pingOpenVpnIfDue() {
        val state = _uiState.value.openVpn
        if (state.servers.isEmpty() || !mayMeasureOpenVpn()) return
        val due = PingSchedule.isDue(openVpnRepository.pingedAt(), System.currentTimeMillis())
        val newList = state.servers.none { it.id in state.pings || it.id in openVpnMeasuredIds }
        if (due || newList) startOpenVpnPing(automatic = true)
    }

    /** Numbers measured so far stay. */
    fun cancelOpenVpnPing() {
        openVpnPingJob?.cancel() ?: return
        openVpnPingJob = null
        updateOpenVpn { it.copy(pingRunning = false) }
        openVpnRepository.storePings(_uiState.value.openVpn.pings, openVpnRepository.pingedAt())
    }

    private fun startOpenVpnPing(automatic: Boolean = false) {
        if (openVpnPingJob != null) return
        updateOpenVpn { it.copy(pingRunning = true, pingProgress = 0f) }
        openVpnMeasuredIds = _uiState.value.openVpn.servers.mapTo(HashSet()) { it.id }
        // Holds when this test is interrupted, so it does not start over a moment later.
        val retryMark = PingSchedule.retryMark(openVpnRepository.pingedAt(), System.currentTimeMillis())
        openVpnRepository.storePings(_uiState.value.openVpn.pings, retryMark)
        openVpnPingJob = viewModelScope.launch {
            val previous = _uiState.value.openVpn.pings
            val measured = HashMap<String, Long>()
            var publishedAt = 0L
            val targets = openVpnRepository.probeTargets()
            openVpnLatencyProbe.measure(targets, ::mayMeasureOpenVpn).collect { (id, ms) ->
                measured[id] = ms
                // Answers arrive in bursts; one list update per burst keeps scrolling smooth.
                val now = SystemClock.elapsedRealtime()
                if (now - publishedAt >= PING_PUBLISH_INTERVAL_MS) {
                    publishedAt = now
                    updateOpenVpn {
                        it.copy(pings = previous + measured, pingProgress = measured.size.toFloat() / targets.size)
                    }
                }
            }
            openVpnPingJob = null
            // A tunnel of another app may have come up meanwhile; that test did not finish.
            val finished = mayMeasureOpenVpn()
            // A finished test drops the old number of a server that no longer answers, but no
            // answer at all means there was no internet.
            val complete = finished && measured.isNotEmpty()
            val pings = if (complete) measured else previous + measured
            openVpnRepository.storePings(pings, if (complete) System.currentTimeMillis() else retryMark)
            updateOpenVpn { it.copy(pings = pings, pingRunning = false) }
            if (finished && measured.isEmpty() && !automatic) {
                showBanner(localized(R.string.hardvpn_ovpn_ping_no_answer), isError = true)
            }
        }
    }

    /** Through a tunnel the time would be that of the connected server plus the tested one. */
    private fun mayMeasureOpenVpn(): Boolean {
        if (_uiState.value.isBusy || _uiState.value.connectRequested || _uiState.value.autoSearching) return false
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        return connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true
    }

    fun selectOpenVpnServer(serverId: String) {
        openVpnRepository.selectServer(serverId)
        updateOpenVpn { it.copy(selectedServerId = serverId) }
        val active = _uiState.value.openVpn.activeServerId
        when {
            active != null && active != serverId -> connectOpenVpn()
            active == null && _uiState.value.isConnected ->
                showBanner(localized(R.string.hardvpn_msg_selected_reconnect))
        }
    }

    /** Pre-connect gate for OpenVPN with the same rules as [prepareWireGuardConnection]. */
    private suspend fun prepareOpenVpnConnection(wantedId: String? = null): Boolean {
        if (connectGuard.get() || _uiState.value.isBusy) return false
        connectGuard.set(true)
        // Taken before the first wait: a cancel or a newer tap during it must end this request.
        val operation = HardVpnConnectionCoordinator.nextOperation()
        connectionOperation = operation
        // Checked before anything is stopped, so a missing server never costs a connection. A daily
        // list can lose the selected server; the best one left takes its place.
        val candidates = if (wantedId != null) listOf(wantedId)
        else listOf(_uiState.value.openVpn.selectedServerId, bestOpenVpnServer(_uiState.value.openVpn)?.id)
        val found = candidates.filterNotNull().distinct().firstNotNullOfOrNull { id ->
            openVpnRepository.config(id)?.let { id to it }
        }
        if (!isStillWanted(operation)) return false
        if (found == null) {
            connectGuard.set(false)
            showBanner(localized(R.string.hardvpn_ovpn_select_first), isError = true)
            return false
        }
        val (serverId, config) = found
        if (_uiState.value.isConnected && _uiState.value.openVpn.activeServerId == serverId) {
            connectGuard.set(false)
            return false
        }
        HardVpnConnectionCoordinator.markPending(ConnectionOwner.OpenVpn)

        if (wireGuardEngine.state() != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.wireGuard.activeProfileId != null
        ) {
            stopWireGuardAndAwait()
            if (!mayContinue(operation)) return false
        }
        if (openVpnEngine.state() != WireGuardEngine.TunnelState.DOWN ||
            _uiState.value.openVpn.activeServerId != null
        ) {
            stopOpenVpnAndAwait()
            if (!mayContinue(operation)) return false
        }
        if (mayEngineBeRunning()) {
            stopEngineAndAwait()
            if (!mayContinue(operation)) return false
        }
        // A confirmed stop released both; this request still needs them.
        connectGuard.set(true)
        HardVpnConnectionCoordinator.markPending(ConnectionOwner.OpenVpn)
        openVpnRepository.selectServer(serverId)
        updateOpenVpn { it.copy(selectedServerId = serverId) }
        pendingOpenVpnServer = serverId to config
        return true
    }

    /** False after a cancel or a newer request, which then finds the guard released. */
    private fun isStillWanted(operation: Long): Boolean {
        if (HardVpnConnectionCoordinator.isCurrent(operation)) return true
        connectGuard.set(false)
        return false
    }

    private fun mayContinue(operation: Long): Boolean {
        if (HardVpnConnectionCoordinator.isCurrent(operation) &&
            _uiState.value.phase != ConnectionPhase.Error
        ) return true
        connectGuard.set(false)
        return false
    }

    /** Called after VpnService permission was granted (or when none was needed). */
    private fun startOpenVpn() {
        val (serverId, config) = pendingOpenVpnServer ?: run {
            connectGuard.set(false)
            return
        }
        pendingOpenVpnServer = null
        val operation = connectionOperation
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connecting,
            statusMessage = null,
            openVpn = _uiState.value.openVpn.copy(activeServerId = serverId),
        )
        // Stored before the start, so a screen opened meanwhile can attribute the tunnel.
        openVpnRepository.setActiveServerId(serverId)
        viewModelScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    openVpnEngine.connect(config) { HardVpnConnectionCoordinator.isCurrent(operation) }
                }
            }
            // Superseded or cancelled: the engine already reverted this start.
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) {
                if (SystemClock.elapsedRealtime() - startedAt >= OPENVPN_GIVEN_UP_MS) {
                    recordOpenVpnResult(serverId, connected = false)
                }
                return@launch
            }
            connectGuard.set(false)
            when (result.getOrDefault(WireGuardEngine.TunnelState.DOWN)) {
                WireGuardEngine.TunnelState.UP -> {
                    recordOpenVpnResult(serverId, connected = true)
                    HardVpnConnectionCoordinator.markActive(ConnectionOwner.OpenVpn)
                    resetTrafficBaseline()
                    followOpenVpnLink(operation, sessionStartedAt = System.currentTimeMillis())
                }

                WireGuardEngine.TunnelState.DOWN -> {
                    // Without internet, or when the engine itself broke, the server is not to blame.
                    if (result.isSuccess && NetworkPath.current(app) == NetworkPath.Direct) {
                        recordOpenVpnResult(serverId, connected = false)
                    }
                    releaseOpenVpn()
                    _uiState.value = _uiState.value.copy(
                        phase = ConnectionPhase.Error,
                        statusMessage = localized(R.string.hardvpn_ovpn_connect_failed),
                    )
                }

                WireGuardEngine.TunnelState.UNKNOWN -> _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_previous_not_stopped),
                )
            }
        }
    }

    private fun recordOpenVpnResult(serverId: String, connected: Boolean) {
        openVpnRepository.recordConnectResult(serverId, connected)
        updateOpenVpn { it.copy(failedIds = openVpnRepository.failedServerIds()) }
    }

    /** Shows Connected only while the server answers; a reconnecting tunnel is Connecting. */
    private fun followOpenVpnLink(operation: Long, sessionStartedAt: Long) {
        val session = openVpnEngine.currentSession() ?: return onOpenVpnDownFromBackend()
        viewModelScope.launch {
            session.state.takeWhile {
                it != OpenVpnSessionState.Ended && HardVpnConnectionCoordinator.isCurrent(operation)
            }.collect { state ->
                val connected = state == OpenVpnSessionState.Connected
                _uiState.value = _uiState.value.copy(
                    phase = if (connected) ConnectionPhase.Connected else ConnectionPhase.Connecting,
                    statusMessage = if (connected) null else localized(R.string.hardvpn_ovpn_reconnecting),
                    sessionStartedAt = sessionStartedAt,
                )
                if (connected) {
                    val openVpn = _uiState.value.openVpn
                    openVpn.servers.firstOrNull { it.id == openVpn.activeServerId }
                        ?.let { recordRecent(RecentEntry(RecentKind.OpenVpn, it.id, it.name)) }
                }
            }
            // The engine's own report can come before the start is handled here, and is ignored then.
            if (HardVpnConnectionCoordinator.isCurrent(operation) &&
                openVpnEngine.state() == WireGuardEngine.TunnelState.DOWN
            ) onOpenVpnDownFromBackend()
        }
    }

    /** Adopts a tunnel that outlived the previous screen; the engine is asked, not a flag. */
    private fun reconcileOpenVpnSession() {
        val serverId = openVpnRepository.activeServerId() ?: return
        if (openVpnEngine.state() == WireGuardEngine.TunnelState.DOWN) {
            openVpnRepository.setActiveServerId(null)
            return
        }
        val operation = HardVpnConnectionCoordinator.nextOperation()
        connectionOperation = operation
        updateOpenVpn { it.copy(activeServerId = serverId) }
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Connecting)
        viewModelScope.launch {
            // Bumping the operation cancelled a start of the previous screen that was still
            // running, so UNKNOWN resolves to UP or DOWN here.
            var waited = 0L
            while (openVpnEngine.state() == WireGuardEngine.TunnelState.UNKNOWN &&
                waited < STOP_CONFIRM_TIMEOUT_MS
            ) {
                delay(STOP_CONFIRM_POLL_MS)
                waited += STOP_CONFIRM_POLL_MS
            }
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            when (openVpnEngine.state()) {
                WireGuardEngine.TunnelState.UP -> {
                    HardVpnConnectionCoordinator.markActive(ConnectionOwner.OpenVpn)
                    // The start time of a session from an earlier screen is unknown.
                    followOpenVpnLink(operation, sessionStartedAt = 0L)
                }

                WireGuardEngine.TunnelState.DOWN -> {
                    releaseOpenVpn()
                    _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnected)
                }

                WireGuardEngine.TunnelState.UNKNOWN -> _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = localized(R.string.hardvpn_msg_previous_not_stopped),
                )
            }
        }
    }

    /** Forgets the tunnel after the engine confirmed that it is down. */
    private fun releaseOpenVpn() {
        HardVpnConnectionCoordinator.markIdle()
        openVpnRepository.setActiveServerId(null)
        updateOpenVpn { it.copy(activeServerId = null) }
    }

    /** Stops the tunnel; it stays the owner unless the engine positively reports DOWN. */
    private suspend fun stopOpenVpnAndAwait() {
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        if (disconnectAndVerify(openVpnEngine)) {
            releaseOpenVpn()
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Disconnected,
                statusMessage = null,
                sessionStartedAt = 0L,
            )
        } else {
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Error,
                statusMessage = localized(R.string.hardvpn_msg_previous_not_stopped),
            )
        }
    }

    /** The tunnel ended without a request from this screen: revoked, refused or failed. */
    private fun onOpenVpnDownFromBackend() {
        if (_uiState.value.openVpn.activeServerId == null) return
        // A running start or stop reports its own result.
        if (connectGuard.get() || _uiState.value.phase == ConnectionPhase.Disconnecting) return
        HardVpnConnectionCoordinator.nextOperation()
        releaseOpenVpn()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Disconnected,
            statusMessage = null,
            sessionStartedAt = 0L,
        )
        showBanner(localized(R.string.hardvpn_ovpn_stopped))
    }

    /** Xray is confirmed up, so by the single-owner rule a tracked OpenVPN session is over. */
    private fun clearOpenVpnSessionIfTracking() {
        if (_uiState.value.openVpn.activeServerId == null) return
        HardVpnConnectionCoordinator.nextOperation()
        releaseOpenVpn()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { openVpnEngine.disconnect() } }
        }
    }

    fun acceptTerms() {
        repository.acceptTerms()
        _uiState.value = _uiState.value.copy(termsAccepted = true)
    }

    fun requestEngineRestart() {
        engine.restartIfRunning()
    }

    fun dismissBanner(id: String) {
        if (_uiState.value.banner?.id == id) {
            _uiState.value = _uiState.value.copy(banner = null)
        }
    }

    fun showBanner(message: String, isError: Boolean = false) {
        // One failed attempt says nothing while the next server is already being tried.
        if (_uiState.value.autoSearching) return
        _uiState.value = _uiState.value.copy(
            banner = UiBanner(message = message, isError = isError)
        )
    }

    fun onDestinationSelected(destination: HardVpnDestination) {
        _uiState.value = _uiState.value.copy(destination = destination)
        // The daily job may not have run yet on a new install, and may have run meanwhile.
        if (destination == HardVpnDestination.OpenVpn) loadOpenVpn(refreshIfEmpty = true)
        if (destination == HardVpnDestination.WireGuard) refreshWireGuard()
    }

    override fun onCleared() {
        super.onCleared()
        connectTimeoutJob?.cancel()
        engine.close()
    }

    companion object {
        /** How long a connect tap waits for the very first server list. */
        private const val FIRST_LIST_TIMEOUT_MS = 15_000L
        private const val FIRST_LIST_WITH_OTHERS_MS = 5_000L
        private const val FIRST_LIST_POLL_MS = 250L

        /** Longest wait for one WireGuard or OpenVPN server of an automatic connection; working ones need about two seconds. */
        private const val AUTO_ATTEMPT_TIMEOUT_MS = 10_000L
        private const val AUTO_VERIFY_TIMEOUT_MS = 5_000L
        private const val QUICK_TEST_STEP_MS = 100L
        private val MEASURED_LISTS = listOf(ConfigDomain.Home, ConfigDomain.Explore)

        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val PING_PUBLISH_INTERVAL_MS = 300L

        /** A working server connects in about two seconds; a user who waited this long gave up on it. */
        private const val OPENVPN_GIVEN_UP_MS = 5_000L

        /** A new network or connection needs a moment before a download can succeed. */
        private const val LIST_UPDATE_SETTLE_MS = 1_500L

        /** How often an open app checks whether a list is due; the check itself uses no traffic. */
        private const val LIST_CHECK_MS = 5 * 60_000L
        private const val EMPTY_LIST_CHECK_MS = 15_000L

        /**
         * Upper bound for a WireGuard handshake when PersistentKeepalive makes
         * the engine initiate by itself (amnezia-go device.go upLocked sends a
         * keepalive only then). Without keepalive the wait is unbounded — see
         * watchFirstHandshake — so no timeout tears an idle tunnel down.
         */
        private const val WG_HANDSHAKE_TIMEOUT_MS = 30_000L
        /** Poll interval of the unbounded first-handshake watch (no keepalive). */
        private const val WG_HANDSHAKE_POLL_MS = 250L
        private const val AUTO_PING_TIMEOUT_MS = 20_000L
        private const val AUTO_PING_POLL_MS = 200L
        private const val MAX_AUTO_PING_SERVERS = 75

        /** Servers per list in one run: without a tap, and after a tap. */
        private const val MAX_AUTO_LIST_SERVERS = 100
        private const val MAX_LIST_SERVERS = 250

        /** The test service stops itself after a batch; a new one must not start into that. */
        private const val PING_BATCH_GAP_MS = 1_000L

        /** How often an open app checks whether a list is due. */
        private const val PING_CHECK_MS = 30_000L
        private const val STOP_CONFIRM_TIMEOUT_MS = 10_000L
        private const val STOP_CONFIRM_POLL_MS = 30L

        /** Interval between repeated stop requests to the Xray daemon. */
        private const val STOP_REPEAT_MS = 300L

        /** How often, and how many times, an ended daemon process is checked to be gone. */
        private const val FORCE_STOP_CHECK_MS = 300L
        private const val FORCE_STOP_CHECKS = 5

        /** Longest engine transition: service start, DNS retries and service teardown. */
        private const val WG_TRANSITION_TIMEOUT_MS = 20_000L
    }
}
