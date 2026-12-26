package com.v2ray.ang.ui.hardvpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

/** Placeholder for the future payment flow: nothing can be bought and no status is claimed. */
@Composable
fun PremiumScreen(onBack: () -> Unit) {
    HardVpnPage {
        ScreenHeader(title = stringResource(R.string.hv_premium), onBack = onBack)
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EmptyState(
                icon = AppIcon.Crown,
                title = "HardVPN Premium",
                body = stringResource(R.string.hv_plans_unavailable),
            )
            PlanRow(stringResource(R.string.hv_plan_monthly))
            PlanRow(stringResource(R.string.hv_plan_yearly))
        }
    }
}

@Composable
private fun PlanRow(title: String) {
    HardVpnCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(text = stringResource(R.string.hv_coming_soon), color = Gold, fontSize = 13.sp)
        }
    }
}

/** Stays empty until real sponsors exist; no name, link or payment address is invented. */
@Composable
fun SponsorsScreen(onBack: () -> Unit) {
    HardVpnPage {
        ScreenHeader(title = stringResource(R.string.hv_sponsors), onBack = onBack)
        EmptyState(
            icon = AppIcon.Heart,
            title = stringResource(R.string.hv_sponsors_empty),
            body = stringResource(R.string.hv_sponsors_body),
        )
    }
}
