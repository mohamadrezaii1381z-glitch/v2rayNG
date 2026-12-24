package com.v2ray.ang.ui.hardvpn

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.ui.AboutActivity
import com.v2ray.ang.ui.base.HelperBaseComponentActivity
import kotlinx.coroutines.launch

/**
 * HardVPN launcher activity.
 *
 * It owns the Android-specific part the Compose UI must not know about: the VpnService
 * permission handshake.
 * All connection state still comes from [HardVpnViewModel], which is fed by the daemon.
 */
class HardVpnActivity : HelperBaseComponentActivity() {

    private val viewModel: HardVpnViewModel by viewModels()

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                viewModel.startEngine()
            } else {
                viewModel.cancelPendingConnection()
            }
        }

    private val requestWireGuardVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                viewModel.startWireGuard()
            } else {
                viewModel.cancelPendingConnection()
            }
        }

    private val requestOpenVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                viewModel.startOpenVpn()
            } else {
                viewModel.cancelPendingConnection()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDarkWindow()
        // On the first launch it is asked after the terms, not on top of them.
        if (savedInstanceState == null && viewModel.uiState.value.termsAccepted) requestNotificationPermission()
    }

    /** Without it Android 13+ hides the notification of a running VPN. */
    private fun requestNotificationPermission() {
        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
    }

    override fun onResume() {
        super.onResume()
        applyDarkWindow()
        // Pick up changes made outside HardVPN (editors, subscription updates) without polling.
        viewModel.refreshAll()
        // The daemon may have died while this screen was hidden; nothing would report that.
        viewModel.syncConnectionState()
    }

    private fun applyDarkWindow() {
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    @Composable
    override fun ScreenContent() {
        BackHandler { moveTaskToBack(false) }
        HardVpnApp(
            viewModel = viewModel,
            onConnectRequest = { domain -> requestConnect(domain) },
            onWireGuardConnectRequest = { profileId -> requestWireGuardConnect(profileId) },
            onDisconnect = { viewModel.disconnect() },
            onOpenVpnConnectRequest = { requestOpenVpnConnect() },
            onAboutRequest = { startActivity(Intent(this, AboutActivity::class.java)) },
            onTermsAccepted = { requestNotificationPermission() },
            onExit = { finish() },
            onRecentConnectRequest = { server -> requestRecentConnect(server) },
        )
    }

    /** One tap on a recent server: the same gate, consent and confirmed stop as any connect. */
    private fun requestRecentConnect(server: HomeServer) {
        if (!viewModel.selectRecent(server)) return
        when (server.kind) {
            RecentKind.Home -> requestConnect(ConfigDomain.Home, replaceCurrent = true)
            RecentKind.Explore -> requestConnect(ConfigDomain.Explore, replaceCurrent = true)
            RecentKind.WireGuard -> requestWireGuardConnect(server.id)
            RecentKind.OpenVpn -> requestOpenVpnConnect()
        }
    }

    private fun requestConnect(domain: ConfigDomain, replaceCurrent: Boolean = false) {
        lifecycleScope.launch {
            if (!viewModel.prepareConnection(domain, replaceCurrent)) return@launch
            if (!viewModel.isVpnMode()) {
                viewModel.startEngine()
                return@launch
            }
            val intent = VpnService.prepare(this@HardVpnActivity)
            if (intent == null) {
                viewModel.startEngine()
            } else {
                requestVpnPermission.launch(intent)
            }
        }
    }

    /**
     * WireGuard connects go through the same Android VPN consent as Xray connects:
     * the AmneziaWG backend's VpnService needs the system grant before it can be
     * brought up. Ownership switching (stopping a running Xray connection first)
     * happens inside the ViewModel gate before this permission step returns.
     */
    private fun requestWireGuardConnect(profileId: String) {
        lifecycleScope.launch {
            if (!viewModel.prepareWireGuardConnection(profileId)) return@launch
            val intent = VpnService.prepare(this@HardVpnActivity)
            if (intent == null) {
                viewModel.startWireGuard()
            } else {
                requestWireGuardVpnPermission.launch(intent)
            }
        }
    }

    private fun requestOpenVpnConnect() {
        lifecycleScope.launch {
            if (!viewModel.prepareOpenVpnConnection()) return@launch
            val intent = VpnService.prepare(this@HardVpnActivity)
            if (intent == null) {
                viewModel.startOpenVpn()
            } else {
                requestOpenVpnPermission.launch(intent)
            }
        }
    }
}
