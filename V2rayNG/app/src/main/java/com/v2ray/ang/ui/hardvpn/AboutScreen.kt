package com.v2ray.ang.ui.hardvpn

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.hardvpn.data.LicenseEntry
import com.v2ray.ang.ui.hardvpn.data.LicenseGroup

private const val PAGE_ABOUT = "about"
private const val PAGE_LICENSES = "licenses"

/** About page, the list of third-party licences, and the text of one licence. */
@Composable
fun AboutNavigation(
    state: AboutUiState,
    onOpenLicense: (LicenseEntry) -> Unit,
    onOpenWebsite: () -> Unit,
    onOpenSource: () -> Unit,
    onOpenIssues: () -> Unit,
    onOpenUpstream: () -> Unit,
    onOpenTranslators: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
) {
    /** One of the page constants, or the id of the licence being read. */
    var page by rememberSaveable { mutableStateOf(PAGE_ABOUT) }
    val back = {
        when (page) {
            PAGE_ABOUT -> onClose()
            PAGE_LICENSES -> page = PAGE_ABOUT
            else -> page = PAGE_LICENSES
        }
    }
    BackHandler(enabled = page != PAGE_ABOUT) { back() }

    when (page) {
        PAGE_ABOUT -> AboutScreen(
            version = state.version,
            onBack = back,
            onLicenses = { page = PAGE_LICENSES },
            onWebsite = onOpenWebsite,
            onSource = onOpenSource,
            onIssues = onOpenIssues,
            onUpstream = onOpenUpstream,
            onTranslators = onOpenTranslators,
        )

        PAGE_LICENSES -> LicensesScreen(
            licenses = state.licenses,
            onBack = back,
            onOpen = { page = it.id },
        )

        else -> {
            // Null only while the index is loading, for example after the process was recreated.
            val entry = state.licenses.firstOrNull { it.id == page }
            LaunchedEffect(entry) { entry?.let(onOpenLicense) }
            LicenseTextScreen(
                entry = entry,
                paragraphs = if (state.openLicenseId == page) state.paragraphs else emptyList(),
                onBack = back,
                onOpenUrl = onOpenUrl,
            )
        }
    }
}

@Composable
private fun AboutScreen(
    version: String,
    onBack: () -> Unit,
    onLicenses: () -> Unit,
    onWebsite: () -> Unit,
    onSource: () -> Unit,
    onIssues: () -> Unit,
    onUpstream: () -> Unit,
    onTranslators: () -> Unit,
) {
    HardVpnPage {
        ScreenHeader(title = stringResource(R.string.title_about), onBack = onBack)
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.hardvpn_mark),
                    contentDescription = null,
                    modifier = Modifier.size(width = 96.dp, height = 76.dp),
                )
                Text(
                    text = stringResource(R.string.app_name),
                    modifier = Modifier.padding(top = 8.dp),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.hv_about_publisher),
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = version,
                    color = Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                )
            }
            HardVpnCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoticeText(stringResource(R.string.hv_about_modified), Color.White)
                    NoticeText(stringResource(R.string.hv_about_gpl))
                    NoticeText(stringResource(R.string.hv_about_independent))
                    Text(
                        text = stringResource(R.string.hv_about_copyright),
                        modifier = Modifier.fillMaxWidth(),
                        color = Muted,
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                    )
                }
            }
            HardVpnCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    AboutRow(
                        title = stringResource(R.string.hv_about_website),
                        onClick = onWebsite,
                        detail = AppConfig.WEBSITE_URL.removePrefix("https://"),
                    )
                    AboutRow(stringResource(R.string.title_oss_license), onLicenses)
                    AboutRow(stringResource(R.string.title_source_code), onSource)
                    AboutRow(stringResource(R.string.hv_about_upstream), onUpstream)
                    AboutRow(stringResource(R.string.title_translators), onTranslators)
                    AboutRow(stringResource(R.string.title_pref_feedback), onIssues)
                }
            }
        }
    }
}

@Composable
private fun NoticeText(text: String, color: Color = Muted) {
    Text(text = text, color = color, fontSize = 13.sp, lineHeight = 22.sp)
}

@Composable
private fun AboutRow(title: String, onClick: () -> Unit, detail: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = Color.White, fontSize = 14.sp, lineHeight = 21.sp)
            if (detail != null) Text(text = detail, color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
        }
        DrawIcon(AppIcon.Chevron, Muted, Modifier.size(18.dp))
    }
}

@Composable
private fun LicensesScreen(
    licenses: List<LicenseEntry>,
    onBack: () -> Unit,
    onOpen: (LicenseEntry) -> Unit,
) {
    HardVpnPage {
        ScreenHeader(title = stringResource(R.string.title_oss_license), onBack = onBack)
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
        ) {
            LicenseGroup.entries.forEach { group ->
                val entries = licenses.filter { it.group == group }
                if (entries.isEmpty()) return@forEach
                item(key = group.name) {
                    SectionLabel(
                        text = stringResource(group.titleRes()),
                        modifier = Modifier.padding(top = 14.dp, bottom = 8.dp),
                    )
                }
                items(entries, key = { it.id }) { entry ->
                    HardVpnCard(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        AboutRow(title = entry.name, onClick = { onOpen(entry) }, detail = entry.license)
                    }
                }
            }
        }
    }
}

private fun LicenseGroup.titleRes(): Int = when (this) {
    LicenseGroup.base -> R.string.hv_licenses_base
    LicenseGroup.engine -> R.string.hv_licenses_engines
    LicenseGroup.data -> R.string.hv_licenses_data
    LicenseGroup.library -> R.string.hv_licenses_libraries
}

/** Licence texts are legal originals: always shown untranslated and left-to-right. */
@Composable
private fun LicenseTextScreen(
    entry: LicenseEntry?,
    paragraphs: List<String>,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    HardVpnPage {
        ScreenHeader(title = entry?.name.orEmpty(), subtitle = entry?.license, onBack = onBack)
        val textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Left)
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entry != null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (entry.copyright.isNotBlank()) {
                            Text(
                                text = entry.copyright,
                                modifier = Modifier.fillMaxWidth(),
                                color = Color.White,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                style = textStyle,
                            )
                        }
                        if (entry.url.isNotBlank()) {
                            PrimaryButton(
                                text = stringResource(R.string.title_source_code),
                                onClick = { onOpenUrl(entry.url) },
                                outlined = true,
                            )
                        }
                    }
                }
            }
            items(paragraphs) { paragraph ->
                Text(
                    text = paragraph,
                    modifier = Modifier.fillMaxWidth(),
                    color = Muted,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    style = textStyle,
                )
            }
        }
    }
}
