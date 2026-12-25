package com.v2ray.ang.ui.hardvpn

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.ui.base.BaseViewModel
import com.v2ray.ang.ui.hardvpn.data.LicenseCatalog
import com.v2ray.ang.ui.hardvpn.data.LicenseEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AboutUiState(
    val version: String = "v${BuildConfig.VERSION_NAME}",
    val licenses: List<LicenseEntry> = emptyList(),
    /** Id of the licence whose text is in [paragraphs]. */
    val openLicenseId: String? = null,
    val paragraphs: List<String> = emptyList(),
)

class AboutViewModel(application: Application) : BaseViewModel(application) {

    private val _uiState = MutableStateFlow(AboutUiState())
    val uiState: StateFlow<AboutUiState> = _uiState.asStateFlow()

    private var openJob: Job? = null

    init {
        viewModelScope.launch {
            val licenses = withContext(Dispatchers.IO) { LicenseCatalog.load(app) }
            _uiState.update { it.copy(licenses = licenses) }
        }
        viewModelScope.launch {
            val core = withContext(Dispatchers.IO) { CoreNativeManager.storedLibVersion() } ?: return@launch
            _uiState.update { it.copy(version = "v${BuildConfig.VERSION_NAME} ($core)") }
        }
    }

    fun openLicense(entry: LicenseEntry) {
        if (_uiState.value.openLicenseId == entry.id) return
        openJob?.cancel()
        openJob = viewModelScope.launch {
            val paragraphs = withContext(Dispatchers.IO) { LicenseCatalog.paragraphs(app, entry) }
            _uiState.update { it.copy(openLicenseId = entry.id, paragraphs = paragraphs) }
        }
    }
}
