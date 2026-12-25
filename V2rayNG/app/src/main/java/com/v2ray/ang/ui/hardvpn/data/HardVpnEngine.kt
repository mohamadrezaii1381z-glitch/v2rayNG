package com.v2ray.ang.ui.hardvpn.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.UUID

/**
 * The single HardVPN <-> v2rayNG engine boundary.
 *
 * Everything here is a thin pass-through to the existing daemon architecture:
 *  - [LauncherManager] starts/stops/restarts the real VpnService (VPN, proxy-only or root),
 *  - [MessageHelper] messages are the established cross-process control channel,
 *  - ping batches reuse [com.v2ray.ang.service.CoreTestService] and persist results in MMKV,
 *  - traffic comes from the daemon's own outbound counters ([AppConfig.MSG_QUERY_TRAFFIC]).
 *
 * No second engine, service or tunnel is created, and no state is fabricated: the UI only
 * ever sees [EngineEvent]s that the daemon actually emitted.
 */
class HardVpnEngine(private val app: AngApplication) : Closeable {

    sealed interface EngineEvent {
        data object Running : EngineEvent
        data object NotRunning : EngineEvent
        data object StartSuccess : EngineEvent
        data class StartFailure(val message: String?) : EngineEvent
        data object StopSuccess : EngineEvent
        data class Traffic(val uplinkTotal: Long, val downlinkTotal: Long) : EngineEvent
        /** One finished test; [delayMs] is negative when the server did not answer. */
        data class PingResult(val requestId: String, val guid: String, val delayMs: Long) : EngineEvent
        /** The batch is over, [completed] false when it was cancelled. */
        data class PingEnded(val requestId: String, val completed: Boolean) : EngineEvent
    }

    private val events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 128)
    val engineEvents: SharedFlow<EngineEvent> = events.asSharedFlow()

    private var closed = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val safeIntent = intent ?: return
            val key = safeIntent.getIntExtra("key", 0)
            val content = stringContentExtra(safeIntent)
            val requestId = safeIntent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
            val event = when (key) {
                AppConfig.MSG_STATE_RUNNING -> EngineEvent.Running
                AppConfig.MSG_STATE_NOT_RUNNING -> EngineEvent.NotRunning
                AppConfig.MSG_STATE_START_SUCCESS -> EngineEvent.StartSuccess
                AppConfig.MSG_STATE_START_FAILURE -> EngineEvent.StartFailure(content)
                AppConfig.MSG_STATE_STOP_SUCCESS -> EngineEvent.StopSuccess
                AppConfig.MSG_TRAFFIC_RESULT -> parseTraffic(content)
                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> safeIntent.serializable<RealPingResult>("content")
                    ?.let { EngineEvent.PingResult(requestId, it.guid, it.delayMillis) }
                AppConfig.MSG_MEASURE_CONFIG_FINISH -> EngineEvent.PingEnded(requestId, completed = true)
                AppConfig.MSG_MEASURE_CONFIG_CANCEL -> EngineEvent.PingEnded(requestId, completed = false)
                else -> null
            }
            if (event != null) events.tryEmit(event)
        }
    }

    init {
        try {
            ContextCompat.registerReceiver(
                app,
                receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_REGISTER_CLIENT, "")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HardVPN engine: failed to register receiver", e)
        }
    }

    companion object {
        private const val DAEMON_ANSWER_TIMEOUT_MS = 1_000L

        /**
         * Reads the broadcast `content` extra as a String without ever
         * throwing. The same broadcast action also carries Serializable
         * payloads (e.g. ping result objects sent for the upstream UI), and
         * `Intent.getStringExtra` on such an intent throws
         * ClassCastException on the device (the value arrives as a lazy
         * parcelled object, not a String). String payloads — start-failure
         * reasons, traffic totals, ping progress — are returned intact;
         * anything else maps to an empty string, which the handlers for the
         * string-carrying message keys already treat as "no detail".
         */
        fun stringContentExtra(intent: Intent): String = try {
            intent.extras?.let { extras -> stringExtraValue(extras.get("content")) }.orEmpty()
        } catch (e: Exception) {
            ""
        }

        /** Pure type check behind [stringContentExtra]; kept Android-free for unit tests. */
        fun stringExtraValue(value: Any?): String = value as? String ?: ""
    }

    private fun parseTraffic(content: String): EngineEvent.Traffic? {
        val parts = content.split(',')
        if (parts.size < 2) return null
        val up = parts[0].toLongOrNull() ?: return null
        val down = parts[1].toLongOrNull() ?: return null
        return EngineEvent.Traffic(up, down)
    }

    fun isVpnMode(): Boolean = SettingsManager.isVpnMode()

    /** Engine selection that the daemon will actually start. */
    fun selectedGuid(): String? = MmkvManager.getSelectServer()

    /**
     * Ensures the geodata files Xray needs (`geosite.dat`, `geoip.dat`) are
     * installed in the app_assets directory before the core starts.
     *
     * HardVpnActivity is the launcher entry, so the upstream main screen's
     * own initialization (`MainViewModel.initialize`) may never have run on a
     * fresh install; starting the core without this step made Xray fail with
     * "failed to open geosite.dat" for any config using geosite: rules. This
     * reuses the existing upstream mechanism ([SettingsManager.initAssets]),
     * which copies the files bundled inside the APK — fully offline, no VPN
     * connection or manual file copy required. Once the files are complete
     * this is only a size check, so it is safe to run on every start.
     */
    fun prepareGeoAssets() {
        try {
            SettingsManager.initAssets(app, app.assets)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HardVPN: geodata initialization failed", e)
        }
    }

    /**
     * Call [prepareGeoAssets] first, off the main thread. False when Android or the server
     * profile refused the start, so no daemon will ever report about it.
     */
    fun start(): Boolean = LauncherManager.startService(app)

    /** Last resort for a daemon that no longer answers, see [LauncherManager.forceStopDaemon]. */
    fun forceStop(): Boolean = LauncherManager.forceStopDaemon(app)

    /**
     * Asks the daemon to stop. True when a daemon handled the request, false when none is
     * running, null when Android did not deliver the answer in time.
     */
    suspend fun stop(): Boolean? = awaitDaemonAnswer { LauncherManager.stopServiceForResult(app, it) }

    /**
     * Asks the daemon for its state; it answers with a Running or NotRunning event. The result
     * has the same meaning as in [stop], so false proves that no core is running.
     */
    suspend fun queryState(): Boolean? = awaitDaemonAnswer {
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_REGISTER_CLIENT, "", it)
    }

    private suspend fun awaitDaemonAnswer(send: ((Boolean) -> Unit) -> Unit): Boolean? {
        val answer = CompletableDeferred<Boolean>()
        send { handled -> answer.complete(handled) }
        return withTimeoutOrNull(DAEMON_ANSWER_TIMEOUT_MS) { answer.await() }
    }

    /**
     * Restarts the active daemon so a new server or DNS setting takes effect. v2rayNG's own
     * restart path is used; if no daemon is running it stays stopped.
     */
    fun restartIfRunning() {
        LauncherManager.restartService(app)
    }

    /** Asks the daemon for this session's traffic totals; it answers with [AppConfig.MSG_TRAFFIC_RESULT]. */
    fun requestTraffic() {
        MessageHelper.sendMsg2Service(app, AppConfig.MSG_QUERY_TRAFFIC, "")
    }

    /** Bounded real-ping batch through the existing test service. */
    fun startPingBatch(guids: List<String>, requestId: String = UUID.randomUUID().toString()) {
        if (guids.isEmpty()) return
        val message = TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START,
            // Naming a source would let the test service sort or prune it afterwards.
            subscriptionId = "",
            serverGuids = guids,
            onlyTcp = false,
        )
        MessageHelper.sendMsg2TestService(app, message, requestId)
    }

    fun cancelPing() {
        MessageHelper.sendMsg2TestService(
            app,
            TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL)
        )
    }

    fun sessionStartedAtMillis(): Long =
        MmkvManager.decodeSettingsLong(AppConfig.CACHE_SESSION_STARTED_AT, 0L)

    override fun close() {
        if (closed) return
        closed = true
        try {
            app.unregisterReceiver(receiver)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HardVPN engine: failed to unregister receiver", e)
        }
    }
}
