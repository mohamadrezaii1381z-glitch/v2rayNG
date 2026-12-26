package com.v2ray.ang.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hardvpn.openvpn.OpenVpnClient
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.hardvpn.HardVpnActivity
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnEngine
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSession
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Android side of one OpenVPN session: the VPN interface, the foreground notification and the
 * thread the OpenVPN 3 core runs on.
 *
 * Runs in the app process, like the AmneziaWG service, because [OpenVpnEngine] owns the session
 * there. It is started only by that engine and never restarts itself: without the engine's
 * session there is no profile to run.
 */
class OpenVpnService : VpnService() {

    private var worker: Worker? = null
    private var networkMonitor: NetworkMonitor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        val session = OpenVpnEngine.get(this).currentSession()
        if (worker == null && session != null && !session.stopRequested) {
            startWorker(session)
        } else if (worker == null) {
            // Withdrawn before Android delivered the start.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startWorker(session: OpenVpnSession) {
        val started = Worker(session)
        worker = started
        running = started
        started.start()
        // Without it the core notices a Wi-Fi to mobile change only after its ping timeout.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            networkMonitor = NetworkMonitor(
                connectivity = connectivity,
                onUnderlyingNetworksChanged = { networks -> onUnderlyingNetworks(started, networks) },
                onHandover = { started.client?.reconnect() },
            ).also { it.register() }
        }
    }

    private fun onUnderlyingNetworks(target: Worker, networks: Array<Network>?) {
        setUnderlyingNetworks(networks)
        target.setOnline(networks != null)
    }

    /** Another VPN took over, or the user turned this one off in the system settings. */
    override fun onRevoke() {
        LogUtil.i(AppConfig.TAG, "OpenVPN service revoked")
        worker?.stopCore() ?: stopSelf()
    }

    override fun onDestroy() {
        networkMonitor?.unregister()
        networkMonitor = null
        val ending = worker
        worker = null
        val engine = OpenVpnEngine.get(this)
        if (ending != null) {
            ending.stopCore()
            thread(name = "OpenVPN-end") {
                ending.awaitStopped()
                if (running === ending) running = null
                engine.onSessionEnded(ending.session)
            }
        } else {
            engine.currentSession()?.takeIf { it.stopRequested }?.let { engine.onSessionEnded(it) }
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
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
        // Generic text only: no server name, address or configuration data.
        val texts = AppLocaleManager.localizedContext(this)
        return NotificationCompat.Builder(this, AppConfig.RAY_NG_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(texts.getString(R.string.hardvpn_ovpn_name))
            .setContentText(texts.getString(R.string.hardvpn_ovpn_notification))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .build()
    }

    /** Runs the core for one [session] on its own thread, because the core blocks until the end. */
    private inner class Worker(val session: OpenVpnSession) : OpenVpnClient.Callback {

        @Volatile
        var client: OpenVpnClient? = null
            private set

        private var builder: Builder? = null
        private var thread: Thread? = null
        private var paused = false
        private val stopping = AtomicBoolean(false)

        fun start() {
            thread = thread(name = "OpenVPN") {
                try {
                    // Loads the native library, so it must not run on the main thread.
                    val created = OpenVpnClient(this)
                    client = created
                    if (!session.stopRequested) {
                        val config = session.config
                        created.run(
                            config.text.toByteArray(),
                            config.username.orEmpty().toByteArray(),
                            config.password.orEmpty().toByteArray(),
                        )
                    }
                } catch (e: Throwable) {
                    // Throwable: a missing native library is an Error, not an Exception.
                    LogUtil.e(AppConfig.TAG, "OpenVPN core could not run", e)
                } finally {
                    client?.close()
                    client = null
                    Handler(Looper.getMainLooper()).post { stopSelf() }
                }
            }
        }

        /**
         * Ends the core's connect call, after which the worker stops the service. The request is
         * repeated, because the core drops a stop that arrives before that call is running.
         */
        fun stopCore() {
            session.requestStop()
            if (!stopping.compareAndSet(false, true)) return
            // Tells a stop by this app from an end by the core, which looks the same in its events.
            if (BuildConfig.TEST_SERVERS) LogUtil.w(AppConfig.TAG, "OpenVPN: stop requested")
            thread(name = "OpenVPN-stop") {
                while (thread?.isAlive == true) {
                    client?.stop()
                    thread?.join(STOP_REPEAT_MS)
                }
            }
        }

        /** Blocks until the core released the VPN interface. */
        fun awaitStopped() {
            thread?.join()
        }

        @Synchronized
        fun setOnline(online: Boolean) {
            if (online == !paused) return
            paused = !online
            if (online) client?.resume() else client?.pause()
        }

        override fun onEvent(name: String, fatal: Boolean) {
            // Release builds keep warnings only, and a test build must show where a server fails.
            if (BuildConfig.TEST_SERVERS) LogUtil.w(AppConfig.TAG, "OpenVPN event: $name")
            else LogUtil.i(AppConfig.TAG, "OpenVPN event: $name")
            session.onCoreEvent(name, fatal)
        }

        override fun protect(fd: Int): Boolean = this@OpenVpnService.protect(fd)

        override fun tunNew(): Boolean {
            builder = Builder().setSession(getString(R.string.app_name)).apply {
                // Otherwise Android treats every connection as metered while the VPN is on.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
            }
            return true
        }

        override fun tunAddress(address: String, prefix: Int): Boolean =
            configure { addAddress(address, prefix) }

        override fun tunRoute(address: String, prefix: Int): Boolean =
            configure { addRoute(address, prefix) }

        /** The core emulates exclusions with plain routes, so it never asks for one. */
        override fun tunExcludeRoute(address: String, prefix: Int): Boolean = false

        override fun tunDns(address: String, unused: Int): Boolean =
            configure { addDnsServer(address) }

        override fun tunSearchDomain(domain: String, unused: Int): Boolean =
            configure { addSearchDomain(domain) }

        override fun tunMtu(mtu: Int): Boolean = configure { setMtu(mtu) }

        override fun tunEstablish(): Int = try {
            // Null means the VPN permission is gone; the core then ends the session.
            builder?.setBlocking(false)?.establish()?.detachFd() ?: -1
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "OpenVPN interface could not be created", e)
            -1
        }

        private fun configure(block: Builder.() -> Builder): Boolean = try {
            builder?.block() != null
        } catch (e: IllegalArgumentException) {
            // The message can hold the pushed address, so only the kind of failure is logged.
            LogUtil.w(AppConfig.TAG, "OpenVPN server pushed an invalid interface setting")
            false
        }
    }

    companion object {
        /** Distinct from the Xray (1) and WireGuard (11) session notifications. */
        private const val NOTIFICATION_ID = 12
        private const val STOP_REPEAT_MS = 200L

        @Volatile
        private var running: Worker? = null

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, OpenVpnService::class.java))
        }

        /**
         * Android keeps a VpnService bound while its interface is open, so `stopService` alone
         * would never destroy it: the core has to close the interface first. A start that
         * Android has not delivered yet is left to onStartCommand, because stopping a service
         * before it entered the foreground crashes the app.
         */
        fun stop() {
            running?.stopCore()
        }

        fun traffic(): Pair<Long, Long>? = running?.client?.traffic()?.let { it[0] to it[1] }
    }
}
