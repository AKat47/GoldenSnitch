package com.akat47.goldensnitch.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.data.Settings

@Composable
fun SettingsScreen(
    settings: Settings,
    notificationsAllowed: Boolean,
    onChange: ((Settings) -> Settings) -> Unit,
    onAllowNotifications: () -> Unit,
    onTest: () -> Unit,
    contentPadding: PaddingValues,
) {
    val gs = LocalGs.current
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenHeader("Settings", "Alerts, background scans and data") }

        item { SectionTitle("Notify me about") }
        item {
            GsCard {
                Column {
                    ToggleRow(
                        "Entry triggers",
                        "BUY / SELL now — the pullback is done and price broke the previous candle",
                        settings.alertTrigger,
                    ) { v -> onChange { it.copy(alertTrigger = v) } }
                    Divider()
                    ToggleRow(
                        "STRONG signals",
                        "A stock scores 80+ on volume, VWAP, relative strength, ORB and EMA trend",
                        settings.alertStrong,
                    ) { v -> onChange { it.copy(alertStrong = v) } }
                    Divider()
                    ToggleRow(
                        "Fresh golden crosses",
                        "50-day average crosses above the 200-day, checked after 4 PM",
                        settings.alertGolden,
                    ) { v -> onChange { it.copy(alertGolden = v) } }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!notificationsAllowed) {
                    OutlinedButton(onClick = onAllowNotifications, modifier = Modifier.weight(1f)) { Text("Allow notifications") }
                }
                OutlinedButton(onClick = onTest, modifier = Modifier.weight(1f)) { Text("Send test alert") }
            }
        }

        item { SectionTitle("Scanning") }
        item {
            GsCard {
                Column {
                    ToggleRow(
                        "Scan in the background",
                        "About every 15 minutes, 09:30–15:30 on weekdays, plus one golden-cross scan after 4 PM. Uses roughly 40–60 MB of data per trading day.",
                        settings.background,
                    ) { v -> onChange { it.copy(background = v) } }
                    Divider()
                    ToggleRow(
                        "Auto-scan while open",
                        "Re-scan intraday every 5 minutes while the app is on screen",
                        settings.autoScan,
                    ) { v -> onChange { it.copy(autoScan = v) } }
                }
            }
        }
        item {
            GsCard(onClick = {
                runCatching {
                    context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }) {
                Column(Modifier.padding(16.dp)) {
                    Text("Battery optimisation", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "If background alerts arrive late, set GoldenSnitch to \"Unrestricted\" here. Android delays background work to save battery.",
                        style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    )
                }
            }
        }

        item { SectionTitle("About") }
        item {
            GsCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Data", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Prices come straight from Yahoo Finance and can lag NSE by up to 15 minutes. Scans run on your phone — there's no server and no login.",
                        style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Strategy", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Same rules as the GoldenSnitch web app: momentum scanner v3 (no-trade window 09:15–09:30, volume ≥ 1.5× gate, RSI 20–80, pullback → trigger state machine) and the 50/200-day golden cross.",
                        style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Not investment advice.", style = MaterialTheme.typography.bodySmall, color = gs.muted)
                }
            }
        }
    }
}

@Composable
private fun Divider() = HorizontalDivider(
    color = MaterialTheme.colorScheme.outlineVariant,
    modifier = Modifier.padding(horizontal = 16.dp),
)

@Composable
private fun ToggleRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
