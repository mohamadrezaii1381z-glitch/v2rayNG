package com.v2ray.ang.ui

import android.content.Intent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.hardvpn.AboutNavigation
import com.v2ray.ang.ui.hardvpn.AboutViewModel
import com.v2ray.ang.ui.hardvpn.HardVpnTheme
import com.v2ray.ang.util.Utils

/** About and licences, opened from the HardVPN home screen and from the advanced drawer. */
class AboutActivity : BaseComponentActivity() {

    private val viewModel: AboutViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        // The page is always dark, whatever the system theme says.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    @Composable
    override fun ScreenContent() = HardVpnTheme {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        AboutNavigation(
            state = state,
            onOpenLicense = viewModel::openLicense,
            onOpenWebsite = { Utils.openUri(this, AppConfig.WEBSITE_URL) },
            onOpenSource = { Utils.openUri(this, AppConfig.APP_URL) },
            onOpenIssues = { Utils.openUri(this, AppConfig.APP_ISSUES_URL) },
            onOpenUpstream = { Utils.openUri(this, AppConfig.UPSTREAM_URL) },
            onOpenTranslators = { startActivity(Intent(this, TranslatorsActivity::class.java)) },
            onOpenUrl = { Utils.openUri(this, it) },
            onClose = { finish() },
        )
    }
}
