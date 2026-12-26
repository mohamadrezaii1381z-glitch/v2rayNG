package com.v2ray.ang.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.hardvpn.HardVpnActivity
import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

/**
 * Foreground-service shell for an active WireGuard (AmneziaWG) session.
 *
 * The AmneziaWG engine's own `GoBackend$VpnService` (inside the pinned AAR)
 * performs the real VPN setup but intentionally stays a plain started service
 * — the upstream engine is never modified. That leaves a tunnel running at
 * plain service importance while the Xray path of this app runs as a foreground
 * service, so this class closes the gap: while the tunnel is confirmed UP the
 * app holds a low-priority, ongoing notification (started from the UI process,
 * which is where the AmneziaWG VpnService lives), and it is torn down on every
 * confirmed-down path.
 *
 * Privacy: the notification carries no profile name, address, endpoint or any
 * other configuration data — only fixed, generic text. It is started and
 * stopped by [com.v2ray.ang.ui.hardvpn.HardVpnViewModel] around confirmed tunnel
 * states, and it ends by itself when the backend reports the tunnel down, so it can
 * never outlive or misrepresent a session.
 */
class WireGuardSessionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildSessionNotification())
        LogUtil.i(AppConfig.TAG, "WireGuard session notification started")
        if (watch == null) watch = scope.launch { stopWithTunnel() }
        // Session-scoped: the system must never resurrect this on its own; the
        // ViewModel re-adopts a still-running tunnel through its state reconcile.
        return START_NOT_STICKY
    }

    /**
     * Another VPN, also Xray started from the quick settings tile, can end the tunnel while no
     * screen exists that would stop this service.
     */
    private suspend fun stopWithTunnel() {
        val engine = WireGuardEngine.get(this)
        // UNKNOWN is a start or stop in progress, whose caller decides about this service.
        engine.stateChanges
            .onSubscription { emit(engine.state()) }
            .first { engine.state() == WireGuardEngine.TunnelState.DOWN }
        LogUtil.i(AppConfig.TAG, "WireGuard session: the tunnel is down, removing the notification")
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        LogUtil.i(AppConfig.TAG, "WireGuard session notification stopped")
        super.onDestroy()
    }

    private fun buildSessionNotification(): Notification {
        NotificationHelper.ensureNotificationChannel(
            context = this,
            channelId = AppConfig.RAY_NG_CHANNEL_ID,
            channelNameRes = R.string.notification_channel_service,
            importance = android.app.NotificationManager.IMPORTANCE_LOW,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HardVpnActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // Generic text only: no profile name, no endpoint, no configuration data.
        return NotificationCompat.Builder(this, AppConfig.RAY_NG_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle("WireGuard")
            .setContentText("AmneziaWG tunnel is active")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .build()
    }

    companion object {
        /** Distinct from the Xray session notification id (1); the two never coexist. */
        private const val NOTIFICATION_ID = 11

        /** Promotes the session notification; safe to call repeatedly. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, WireGuardSessionService::class.java),
                )
            } catch (e: Exception) {
                // Never let notification bookkeeping break the tunnel itself.
                LogUtil.e(AppConfig.TAG, "WireGuard session notification start failed", e)
            }
        }

        /** Removes the session notification; safe to call when it is not running. */
        fun stop(context: Context) {
            try {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, WireGuardSessionService::class.java),
                )
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "WireGuard session notification stop failed", e)
            }
        }
    }
}
