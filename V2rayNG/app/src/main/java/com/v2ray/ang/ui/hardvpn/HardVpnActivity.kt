package com.v2ray.ang.ui.hardvpn

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.ui.AboutActivity
import com.v2ray.ang.ui.base.HelperBaseComponentActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.flow.filterNotNull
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

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onConsentResult(granted = it.resultCode == RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDarkWindow()
        // On the first launch it is asked after the terms, not on top of them.
        if (savedInstanceState == null && viewModel.uiState.value.termsAccepted) requestNotificationPermission()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { showVpnQuestions() } }
    }

    /** Without it Android 13+ hides the notification of a running VPN. */
    private fun requestNotificationPermission() {
        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
    }

    override fun onStart() {
        super.onStart()
        viewModel.onScreenVisible(true)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) viewModel.onScreenVisible(false)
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
            onConnectRequest = { domain -> viewModel.connect(domain) },
            onWireGuardConnectRequest = { profileId -> viewModel.connectWireGuard(profileId) },
            onDisconnect = { viewModel.disconnect() },
            onOpenVpnConnectRequest = { viewModel.connectOpenVpn() },
            onAboutRequest = { startActivity(Intent(this, AboutActivity::class.java)) },
            onTermsAccepted = { requestNotificationPermission() },
            onExit = { finish() },
            onRecentConnectRequest = { server -> requestRecentConnect(server) },
        )
    }

    /** One tap on a recent server: the same gate, consent and confirmed stop as any connect. */
    private fun requestRecentConnect(server: HomeServer) {
        viewModel.selectRecent(server)
        when (server.kind) {
            RecentKind.Home -> viewModel.connect(ConfigDomain.Home, replaceCurrent = true)
            RecentKind.Explore -> viewModel.connect(ConfigDomain.Explore, replaceCurrent = true)
            RecentKind.WireGuard -> viewModel.connectWireGuard(server.id)
            RecentKind.OpenVpn -> viewModel.connectOpenVpn()
        }
    }

    private suspend fun showVpnQuestions() {
        viewModel.consentRequest.filterNotNull().collect { question ->
            viewModel.onConsentShown()
            try {
                vpnConsent.launch(question)
            } catch (e: ActivityNotFoundException) {
                LogUtil.e(AppConfig.TAG, "HardVPN: this device has no VPN permission dialog", e)
                viewModel.onConsentUnavailable()
            }
        }
    }
}
