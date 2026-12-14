package com.v2ray.ang.ui.hardvpn

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AngApplication
import com.v2ray.ang.service.WireGuardSessionService
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.HardVpnConnectionCoordinator
import com.v2ray.ang.ui.hardvpn.data.HardVpnEngine
import com.v2ray.ang.ui.hardvpn.data.HardVpnRepository
import com.v2ray.ang.ui.hardvpn.data.WireGuardConfigSupport
import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine
import com.v2ray.ang.ui.hardvpn.data.toOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val manualServers: List<SafeServer> = emptyList(),
    val manualSources: List<SourceUi> = emptyList(),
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
    val manualLoading: Boolean = false,
    val refreshing: Boolean = false,
    val importing: Boolean = false,
    val pingRunning: Boolean = false,
    val banner: UiBanner? = null,
    val wireGuard: WireGuardUiState = WireGuardUiState(),
) {
    val isConnected: Boolean get() = phase == ConnectionPhase.Connected
    val isBusy: Boolean get() = phase == ConnectionPhase.Connecting ||
            phase == ConnectionPhase.Disconnecting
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
    private val wireGuardEngine = WireGuardEngine(app)

    /** Profile chosen by [prepareWireGuardConnection], consumed by [startWireGuard]. */
    @Volatile
    private var pendingWireGuardProfileId: String? = null

    private val _uiState = MutableStateFlow(HardVpnUiState())
    val uiState: StateFlow<HardVpnUiState> = _uiState.asStateFlow()

    private val connectGuard = AtomicBoolean(false)
    private var connectTimeoutJob: Job? = null
    private var lastTrafficRequestAt = 0L
    private var lastTrafficUplink = 0L
    private var lastTrafficDownlink = 0L
    private var lastTrafficSampleAt = 0L
    private var pendingDomain: ConfigDomain = ConfigDomain.Home

    /**
     * Operation id of the newest connection request, issued by
     * [HardVpnConnectionCoordinator.nextOperation]. Asynchronous callbacks (such as the
     * connect-timeout) compare their captured id against the coordinator's current id and
     * ignore themselves when a newer request has superseded them.
     */
    @Volatile
    private var connectionOperation: Long = 0L
    private var initialized = false

    init {
        collectEngineEvents()
        refreshAll()
        // First-launch geodata initialization, off the main thread: install
        // geosite.dat/geoip.dat from the APK assets as soon as HardVPN opens
        // so a fresh install can connect without ever opening the upstream
        // main screen. engine.start() re-checks synchronously before the
        // core starts, so this is an optimization, not the only guarantee.
        viewModelScope.launch {
            withContext(Dispatchers.IO) { engine.prepareGeoAssets() }
        }
        reconcileWireGuardSession()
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
     *  - anything else → clear the persisted id and ensure no stale session
     *    notification survives, so the UI can never claim a dead tunnel.
     */
    private fun reconcileWireGuardSession() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) { wireGuardEngine.state() }
            val persisted = repository.wireGuardActiveProfileId()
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
                        statusMessage = "Waiting for first handshake",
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

                    is HardVpnEngine.EngineEvent.PingProgress -> Unit
                    HardVpnEngine.EngineEvent.PingFinished -> {
                        _uiState.value = _uiState.value.copy(pingRunning = false)
                        refreshAll()
                    }

                    HardVpnEngine.EngineEvent.PingCancelled -> {
                        _uiState.value = _uiState.value.copy(pingRunning = false)
                    }
                }
            }
        }

        // Backend-reported tunnel teardown (revocation by another VPN, engine
        // service destruction): reflected immediately so the UI never keeps a
        // stale Connected for a tunnel the backend already closed.
        viewModelScope.launch {
            wireGuardEngine.stateChanges.collect { state ->
                if (state == WireGuardEngine.TunnelState.DOWN) onTunnelDownFromBackend()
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
        showBanner("The WireGuard tunnel stopped")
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
        clearWireGuardSessionIfTracking()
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
        clearWireGuardSessionIfTracking()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        HardVpnConnectionCoordinator.markActive(pendingDomain.toOwner())
        val startedAt = engine.sessionStartedAtMillis()
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connected,
            statusMessage = null,
            sessionStartedAt = startedAt,
        )
        resetTrafficBaseline()
        engine.requestTraffic()
    }

    private fun onEngineStopped() {
        // A "not running" report from the daemon describes the Xray engine. During an
        // active WireGuard session that is expected and must not reset the shared
        // phase or release WireGuard ownership — only the backend's own tunnel
        // events (or a confirmed disconnect) may do that.
        if (_uiState.value.wireGuard.activeProfileId != null) return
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
        // A daemon start failure while a WireGuard session is tracked belongs to a
        // competing Xray start attempt, not to the tunnel this UI is showing; the
        // backend's own DOWN event decides the WireGuard session's fate.
        if (_uiState.value.wireGuard.activeProfileId != null) return
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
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
        if (text.isEmpty()) return "The VPN service could not start"
        val cleaned = text
            .replace(Regex("(?i)[a-z][a-z0-9+.-]*://\\S+"), " ")
            .replace(Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"), " ")
            .replace(Regex("(?i)\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.take(120).ifEmpty { "The VPN service could not start" }
    }

    // ------------------------------------------------------------------
    // Connection lifecycle
    // ------------------------------------------------------------------

    /**
     * Resolves which server the engine should use and validates that one exists.
     * Returns false when there is nothing to connect to; the UI then shows the reason.
     */
    suspend fun prepareConnection(domain: ConfigDomain): Boolean {
        if (connectGuard.get() || _uiState.value.isBusy) return false
        if (_uiState.value.isConnected && _uiState.value.activeDomain == domain) return false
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
        if (wireGuardState != WireGuardEngine.TunnelState.DOWN) {
            stopWireGuardAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (_uiState.value.isConnected && _uiState.value.wireGuard.activeProfileId != null) {
            stopWireGuardAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (_uiState.value.isConnected) {
            stopEngineAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }

        val chosen: SafeServer? = withContext(Dispatchers.IO) {
            if (domain == ConfigDomain.Home && repository.isAutoSelect(ConfigDomain.Home)) {
                resolveAutoServer()
            } else {
                val selected = repository.selectedGuid(domain)
                if (selected.isNullOrBlank()) {
                    null
                } else {
                    repository.load(domain).servers.firstOrNull { it.guid == selected }
                        ?: if (domain == ConfigDomain.Manual) {
                            repository.loadManual().firstOrNull { it.guid == selected }
                        } else null
                }
            }
        }

        if (chosen == null) {
            connectGuard.set(false)
            HardVpnConnectionCoordinator.markIdle()
            showBanner(
                when {
                    domain == ConfigDomain.Manual -> "Select a manual configuration first"
                    domain == ConfigDomain.Explore -> "Select an ExploreVPN server first"
                    repository.isAutoSelect(ConfigDomain.Home) ->
                        "No Home server answered the latency test. Add or refresh a source, then retry."

                    else -> "Select a Home server first"
                },
                isError = true
            )
            return false
        }

        repository.selectServer(chosen.guid, domain)
        refreshActiveServer()
        return true
    }

    /**
     * Stops the running engine and suspends until the daemon confirms termination
     * (phase leaves Connected/Disconnecting) or a bounded timeout elapses. The next
     * connection is never started before this returns.
     */
    private suspend fun stopEngineAndAwait() {
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        engine.stop()
        var waited = 0L
        while (waited < STOP_CONFIRM_TIMEOUT_MS) {
            if (_uiState.value.phase == ConnectionPhase.Disconnected ||
                _uiState.value.phase == ConnectionPhase.Error
            ) return
            delay(STOP_CONFIRM_POLL_MS)
            waited += STOP_CONFIRM_POLL_MS
        }
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Error,
            statusMessage = "The previous connection did not stop. Try again.",
        )
    }

    /** Called after VpnService permission was granted (or when no permission is needed). */
    fun startEngine() {
        if (_uiState.value.isConnected) {
            connectGuard.set(false)
            return
        }
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connecting,
            statusMessage = null,
        )
        engine.start()
        val operation = connectionOperation
        connectTimeoutJob?.cancel()
        connectTimeoutJob = viewModelScope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) return@launch
            if (_uiState.value.phase == ConnectionPhase.Connecting) {
                // The daemon never confirmed the tunnel: report it instead of faking success.
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = "No response from the VPN service. Try again.",
                )
                connectGuard.set(false)
            }
        }
    }

    fun cancelPendingConnection() {
        // Permission denied: no service start was requested, so just release the guard.
        HardVpnConnectionCoordinator.nextOperation()
        connectGuard.set(false)
        if (_uiState.value.phase == ConnectionPhase.Connecting) {
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Disconnected,
                statusMessage = null,
            )
        }
    }

    /**
     * Real cancellation of an in-flight connection attempt: invalidates pending callbacks
     * and asks the daemon to stop, instead of only changing the UI state.
     */
    fun cancelConnection() {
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
                    if (disconnectWireGuardAndVerify()) {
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
                            statusMessage = "The WireGuard tunnel could not be confirmed stopped. Try again.",
                        )
                    }
                }
            } else {
                engine.stop()
            }
        }
    }

    fun disconnect() {
        if (_uiState.value.phase == ConnectionPhase.Disconnecting) return
        // A WireGuard-owned connection is stopped through the AmneziaWG backend;
        // anything else is the Xray daemon's.
        if (_uiState.value.wireGuard.activeProfileId != null) {
            disconnectWireGuard()
            return
        }
        HardVpnConnectionCoordinator.nextOperation()
        connectTimeoutJob?.cancel()
        connectGuard.set(false)
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        engine.stop()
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
     * Bounded auto-select: cached measured results first, then one small real-ping batch.
     * Never pings every server and never invents a latency value.
     */
    private suspend fun resolveAutoServer(): SafeServer? {
        repository.fastestMeasured(ConfigDomain.Home)?.let { return it }

        val candidates = repository.eligibleServers(ConfigDomain.Home)
        if (candidates.isEmpty()) return null

        candidates.groupBy { it.sourceId }
            .entries
            .take(MAX_AUTO_PING_SOURCES)
            .forEach { (sourceId, servers) ->
                engine.startPingBatch(sourceId, servers.take(MAX_AUTO_PING_SERVERS).map { it.guid })
            }
        _uiState.value = _uiState.value.copy(pingRunning = true)

        var waited = 0L
        while (waited < AUTO_PING_TIMEOUT_MS && viewModelScope.isActive) {
            delay(AUTO_PING_POLL_MS)
            waited += AUTO_PING_POLL_MS
            repository.fastestMeasured(ConfigDomain.Home)?.let { best ->
                engine.cancelPing()
                return best
            }
        }
        engine.cancelPing()
        return repository.fastestMeasured(ConfigDomain.Home)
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
            }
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
        loadManual()
        refreshActiveServer()
        _uiState.value = _uiState.value.copy(
            selectedHome = repository.selectedGuid(ConfigDomain.Home),
            selectedExplore = repository.selectedGuid(ConfigDomain.Explore),
            selectedManual = repository.selectedGuid(ConfigDomain.Manual),
            autoSelect = repository.isAutoSelect(ConfigDomain.Home),
            activeDomain = repository.activeDomain(),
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
                ConfigDomain.Home -> _uiState.value.copy(home = snapshot, homeLoading = false)
                ConfigDomain.Explore -> _uiState.value.copy(explore = snapshot, exploreLoading = false)
                ConfigDomain.Manual -> _uiState.value
            }
        }
    }

    private fun loadManual() {
        _uiState.value = _uiState.value.copy(manualLoading = true)
        viewModelScope.launch {
            val servers = repository.loadManual()
            _uiState.value = _uiState.value.copy(
                manualServers = servers,
                manualSources = repository.manualSources(),
                manualLoading = false,
                selectedManual = repository.selectedGuid(ConfigDomain.Manual),
            )
        }
    }

    /** Refreshes one Import Config subscription; only Import Config data is touched. */
    fun refreshManualSource(sourceId: String) {
        if (_uiState.value.refreshing) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            val report = repository.refresh(ConfigDomain.Manual, sourceId)
            _uiState.value = _uiState.value.copy(refreshing = false)
            loadManual()
            showBanner(
                if (report.updatedSources > 0) "Import Config subscription updated"
                else "Refresh failed. Previously imported servers were kept.",
                isError = report.updatedSources == 0,
            )
        }
    }

    /** Deletes one Import Config subscription and only its own configurations. */
    fun removeManualSource(sourceId: String) {
        repository.removeSource(ConfigDomain.Manual, sourceId)
        loadManual()
        showBanner("Import Config subscription removed")
    }

    private fun refreshActiveServer() {
        val guid = engine.selectedGuid()
        val domain = repository.activeDomain()
        val ping = guid?.let { repository.persistedPing(it) }
        _uiState.value = _uiState.value.copy(
            activeDomain = domain,
            activeServerName = repository.activeServerLabel(),
            activeServerCountryCode = repository.activeServerCountryCode(),
            activeServerLocation = countryDisplayName(repository.activeServerCountryCode()).orEmpty(),
            activeServerPing = ping,
            activeSourceLabel = when (domain) {
                ConfigDomain.Home -> "Home VPN"
                ConfigDomain.Explore -> "ExploreVPN"
                ConfigDomain.Manual -> "Manual import"
            },
        )
    }

    // ------------------------------------------------------------------
    // Selection
    // ------------------------------------------------------------------

    fun selectServer(domain: ConfigDomain, guid: String) {
        repository.selectServer(guid, domain)
        if (domain == ConfigDomain.Home) {
            repository.setAutoSelect(false)
        }
        _uiState.value = _uiState.value.copy(
            selectedHome = repository.selectedGuid(ConfigDomain.Home),
            selectedExplore = repository.selectedGuid(ConfigDomain.Explore),
            selectedManual = repository.selectedGuid(ConfigDomain.Manual),
            autoSelect = repository.isAutoSelect(ConfigDomain.Home),
        )
        refreshActiveServer()
        if (_uiState.value.isConnected) {
            // Selection never restarts the tunnel by itself. The running connection keeps
            // its configuration until the user presses Connect, which goes through the
            // centralized stop-confirm-start sequence.
            showBanner("Selected. Press Connect to switch to it.")
        }
    }

    fun setAutoSelect(enabled: Boolean) {
        repository.setAutoSelect(enabled)
        _uiState.value = _uiState.value.copy(autoSelect = enabled)
    }

    fun selectAutoMode() {
        repository.setAutoSelect(true)
        _uiState.value = _uiState.value.copy(autoSelect = true)
        refreshActiveServer()
    }

    // ------------------------------------------------------------------
    // Sources
    // ------------------------------------------------------------------

    fun refreshDomain(domain: ConfigDomain) {
        if (_uiState.value.refreshing) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            val report = repository.refresh(domain)
            _uiState.value = _uiState.value.copy(refreshing = false)
            refreshAll()
            showBanner(
                when {
                    report.nothingConfigured ->
                        if (domain == ConfigDomain.Explore) {
                            "No ExploreVPN source is configured yet"
                        } else {
                            "No Home subscription is configured yet"
                        }

                    report.updatedSources == 0 && report.failedSources > 0 ->
                        "Refresh failed. Previously imported servers were kept."

                    report.failedSources > 0 ->
                        "${report.updatedSources} source(s) updated, ${report.failedSources} failed. Existing servers were kept."

                    else -> "${report.updatedSources} source(s) updated"
                },
                isError = report.nothingConfigured || (report.updatedSources == 0 && report.failedSources > 0),
            )
        }
    }

    /** Refreshes one source of [domain]; other sources keep their last-known-good data. */
    fun refreshSource(domain: ConfigDomain, sourceId: String) {
        if (_uiState.value.refreshing) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(refreshing = true)
            val report = repository.refresh(domain, sourceId)
            _uiState.value = _uiState.value.copy(refreshing = false)
            refreshAll()
            showBanner(
                when {
                    report.updatedSources == 0 && report.failedSources > 0 ->
                        "Refresh failed. Previously imported servers were kept."

                    report.failedSources > 0 ->
                        "${report.updatedSources} source(s) updated, ${report.failedSources} failed. Existing servers were kept."

                    else -> "${report.updatedSources} source(s) updated"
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
                            "Source added with $count configuration(s)"
                        } else {
                            "Source saved, but it returned no usable configuration"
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
        showBanner("Source removed")
    }

    // ------------------------------------------------------------------
    // Ping
    // ------------------------------------------------------------------

    fun pingDomain(domain: ConfigDomain) {
        if (_uiState.value.pingRunning) return
        viewModelScope.launch {
            val snapshot = repository.load(domain)
            if (snapshot.servers.isEmpty()) {
                showBanner("Nothing to test yet", isError = true)
                return@launch
            }
            _uiState.value = _uiState.value.copy(pingRunning = true)
            snapshot.sources.take(MAX_PING_SOURCES).forEach { source ->
                val guids = repository.guidsOf(source.id).take(MAX_PING_SERVERS)
                engine.startPingBatch(source.id, guids)
            }
            showBanner("Testing latency on real servers")
        }
    }

    fun pingManualServers() {
        val guids = _uiState.value.manualServers.map { it.guid }
        if (guids.isEmpty()) {
            showBanner("No manual configuration to test", isError = true)
            return
        }
        _uiState.value = _uiState.value.copy(pingRunning = true)
        engine.startPingBatch(HardVpnRepository.MANUAL_BUCKET, guids)
    }

    fun pingSingle(domain: ConfigDomain, guid: String) {
        _uiState.value = _uiState.value.copy(pingRunning = true)
        engine.startPingBatch("", listOf(guid))
    }

    // ------------------------------------------------------------------
    // Manual import
    // ------------------------------------------------------------------

    fun importText(text: String?) {
        if (_uiState.value.importing) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(importing = true)
            val result = repository.importManualText(text)
            _uiState.value = _uiState.value.copy(importing = false)
            loadManual()
            showBanner(result.message, isError = !result.success)
        }
    }

    fun deleteManual(guid: String) {
        val removed = repository.removeManualProfile(guid)
        loadManual()
        showBanner(
            if (removed) "Configuration deleted" else "This configuration cannot be deleted here",
            isError = !removed,
        )
    }

    fun renameManual(guid: String, newName: String) {
        val renamed = repository.renameManualProfile(guid, newName)
        loadManual()
        showBanner(
            if (renamed) "Configuration renamed" else "Name cannot be empty",
            isError = !renamed,
        )
    }

    // ------------------------------------------------------------------
    // WireGuard (AmneziaWG)
    // ------------------------------------------------------------------

    fun refreshWireGuard() {
        _uiState.value = _uiState.value.copy(
            wireGuard = _uiState.value.wireGuard.copy(
                profiles = repository.wireGuardProfiles(),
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
                showBanner("The AmneziaWG engine rejected this configuration", isError = true)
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
                saved.error ?: "WireGuard profile imported",
                isError = saved.profile == null,
            )
        }
    }

    fun deleteWireGuardProfile(profileId: String) {
        if (_uiState.value.wireGuard.activeProfileId == profileId && _uiState.value.isConnected) {
            showBanner("Disconnect the active WireGuard profile first", isError = true)
            return
        }
        repository.removeWireGuardProfile(profileId)
        refreshWireGuard()
        showBanner("WireGuard profile deleted")
    }

    /**
     * Pre-connect gate for WireGuard, mirroring [prepareConnection]: refuses while another
     * operation is in flight, and fully stops a running Xray connection (confirmed by the
     * daemon) before the AmneziaWG tunnel may take over the Android VPN slot.
     */
    suspend fun prepareWireGuardConnection(profileId: String): Boolean {
        if (connectGuard.get() || _uiState.value.isBusy) return false
        if (_uiState.value.isConnected && _uiState.value.wireGuard.activeProfileId == profileId) return false
        connectGuard.set(true)
        connectionOperation = HardVpnConnectionCoordinator.nextOperation()
        val operation = connectionOperation
        HardVpnConnectionCoordinator.markPending(ConnectionOwner.WireGuard)

        if (_uiState.value.isConnected && _uiState.value.wireGuard.activeProfileId == null) {
            stopEngineAndAwait()
            if (!HardVpnConnectionCoordinator.isCurrent(operation) ||
                _uiState.value.phase == ConnectionPhase.Error
            ) {
                connectGuard.set(false)
                return false
            }
        }
        if (repository.wireGuardConfigText(profileId) == null) {
            connectGuard.set(false)
            HardVpnConnectionCoordinator.markIdle()
            showBanner("WireGuard profile is missing. Import it again.", isError = true)
            return false
        }
        pendingWireGuardProfileId = profileId
        return true
    }

    /** Called after VpnService permission was granted (or when none was needed). */
    fun startWireGuard() {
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
        viewModelScope.launch {
            // Explicit result type: connect() returns WireGuardEngine.TunnelState,
            // so inference never depends on the AmneziaWG AAR's enum types.
            val result: Result<WireGuardEngine.TunnelState> = withContext(Dispatchers.IO) {
                runCatching {
                    val text = repository.wireGuardConfigText(profileId)
                        ?: throw IllegalStateException("profile missing")
                    wireGuardEngine.connect(text)
                }
            }
            // State UP only means the TUN and Go device were created — an accepted
            // start request, not a connection.
            val established = result.isSuccess && result.getOrNull() == WireGuardEngine.TunnelState.UP
            if (!HardVpnConnectionCoordinator.isCurrent(operation)) {
                // Superseded/cancelled while the backend was connecting: tear the
                // tunnel back down so a late UP never survives invisibly.
                withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
                return@launch
            }
            connectGuard.set(false)
            if (!established) {
                HardVpnConnectionCoordinator.markIdle()
                stopWireGuardSessionSupport()
                _uiState.value = _uiState.value.copy(
                    phase = ConnectionPhase.Error,
                    statusMessage = "The WireGuard tunnel could not start",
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
                _uiState.value = _uiState.value.copy(statusMessage = "Waiting for first handshake")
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
            withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
            HardVpnConnectionCoordinator.markIdle()
            stopWireGuardSessionSupport()
            _uiState.value = _uiState.value.copy(
                phase = ConnectionPhase.Error,
                statusMessage = "The WireGuard server did not complete a handshake",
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
                delay(WG_HANDSHAKE_POLL_MS)
            }
        }
    }

    private fun markWireGuardHandshakeConfirmed() {
        _uiState.value = _uiState.value.copy(
            phase = ConnectionPhase.Connected,
            statusMessage = null,
            sessionStartedAt = System.currentTimeMillis(),
        )
    }

    fun disconnectWireGuard() {
        if (_uiState.value.phase == ConnectionPhase.Disconnecting) return
        HardVpnConnectionCoordinator.nextOperation()
        connectGuard.set(false)
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        viewModelScope.launch {
            if (disconnectWireGuardAndVerify()) {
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
                    statusMessage = "The WireGuard tunnel could not be confirmed stopped. Try again.",
                )
            }
        }
    }

    /**
     * Requests a WireGuard disconnect on IO and polls the backend until it
     * positively reports DOWN. Returns false on UP or UNKNOWN at the deadline:
     * a failed state query is never treated as proof the tunnel stopped.
     */
    private suspend fun disconnectWireGuardAndVerify(): Boolean {
        withContext(Dispatchers.IO) { runCatching { wireGuardEngine.disconnect() } }
        var waited = 0L
        while (true) {
            val state = withContext(Dispatchers.IO) { wireGuardEngine.state() }
            if (state == WireGuardEngine.TunnelState.DOWN) return true
            if (waited >= STOP_CONFIRM_TIMEOUT_MS) return false
            delay(STOP_CONFIRM_POLL_MS)
            waited += STOP_CONFIRM_POLL_MS
        }
    }

    /** Stops a running WireGuard tunnel; only a positively confirmed DOWN lets callers proceed. */
    private suspend fun stopWireGuardAndAwait() {
        _uiState.value = _uiState.value.copy(phase = ConnectionPhase.Disconnecting)
        if (disconnectWireGuardAndVerify()) {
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
                statusMessage = "The previous connection did not stop. Try again.",
            )
        }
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
        _uiState.value = _uiState.value.copy(
            banner = UiBanner(message = message, isError = isError)
        )
    }

    fun onDestinationSelected(destination: HardVpnDestination) {
        _uiState.value = _uiState.value.copy(destination = destination)
        if (destination == HardVpnDestination.ImportConfig) loadManual()
        if (destination == HardVpnDestination.WireGuard) refreshWireGuard()
    }

    override fun onCleared() {
        super.onCleared()
        connectTimeoutJob?.cancel()
        engine.close()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /**
         * Upper bound for a WireGuard handshake when PersistentKeepalive makes
         * the engine initiate by itself (amnezia-go device.go upLocked sends a
         * keepalive only then). Without keepalive the wait is unbounded — see
         * watchFirstHandshake — so no timeout tears an idle tunnel down.
         */
        private const val WG_HANDSHAKE_TIMEOUT_MS = 30_000L
        /** Poll interval of the unbounded first-handshake watch (no keepalive). */
        private const val WG_HANDSHAKE_POLL_MS = 1_000L
        private const val AUTO_PING_TIMEOUT_MS = 20_000L
        private const val AUTO_PING_POLL_MS = 1_500L
        private const val MAX_AUTO_PING_SOURCES = 3
        private const val MAX_AUTO_PING_SERVERS = 25
        private const val MAX_PING_SOURCES = 20
        private const val MAX_PING_SERVERS = 250
        private const val STOP_CONFIRM_TIMEOUT_MS = 10_000L
        private const val STOP_CONFIRM_POLL_MS = 100L
    }
}
