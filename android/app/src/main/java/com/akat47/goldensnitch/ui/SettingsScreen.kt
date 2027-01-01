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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.data.Settings
import com.akat47.goldensnitch.data.angel.AngelCreds
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveState
import com.akat47.goldensnitch.live.LiveStatus

@Composable
fun SettingsScreen(
    settings: Settings,
    notificationsAllowed: Boolean,
    onChange: ((Settings) -> Settings) -> Unit,
    onAllowNotifications: () -> Unit,
    onTest: () -> Unit,
    contentPadding: PaddingValues,
    angel: AngelCreds? = null,
    angelCheck: String? = null,
    live: LiveStatus = LiveStatus(),
    onSaveAngel: (AngelCreds) -> Unit = {},
    onTestAngel: () -> Unit = {},
    onClearAngel: () -> Unit = {},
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    Divider()
                    ToggleRow(
                        "Nearing a golden cross",
                        "A stock's 50-day average is about 5 sessions from crossing above its 200-day (if the price holds). Once per approach.",
                        settings.alertNearing,
                    ) { v -> onChange { it.copy(alertNearing = v) } }
                    Divider()
                    ToggleRow(
                        "Daily check-in",
                        "One notification after the first scan each trading day, even when nothing qualifies, so you know scanning ran",
                        settings.alertCheckin,
                    ) { v -> onChange { it.copy(alertCheckin = v) } }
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

        item { SectionTitle("Live data · Angel One") }
        item {
            AngelCard(
                creds = angel,
                check = angelCheck,
                liveMode = settings.liveMode,
                live = live,
                onLiveMode = { v -> onChange { it.copy(liveMode = v) } },
                onSave = onSaveAngel,
                onTest = onTestAngel,
                onClear = onClearAngel,
            )
        }

        item { SectionTitle("Scanning") }
        item {
            GsCard {
                Column {
                    ToggleRow(
                        "Auto-scan in market hours",
                        "Starts at 09:00 on weekdays, builds today's universe, then scans every 5 minutes from 09:35 to 14:45 and alerts you — with the app closed. " +
                            "Shows a quiet ongoing notification while it runs. Uses Angel One's live prices when Live mode is on, otherwise Yahoo.",
                        settings.autoScan,
                    ) { v -> onChange { it.copy(autoScan = v) } }
                    if (settings.autoScan || settings.liveMode || live.state != LiveState.OFF) {
                        ScannerStatus(live)
                    }
                    Divider()
                    ToggleRow(
                        "Golden-cross scan after 4 PM",
                        "Scans all NSE stocks once each weekday after 4 PM (in the background, or when you open the app), and runs backup intraday scans about every 15 minutes if the auto-scan isn't running. Roughly 40–60 MB of data per trading day.",
                        settings.background,
                    ) { v -> onChange { it.copy(background = v) } }
                }
            }
        }
        item { SectionTitle("Paper trading") }
        item {
            GsCard {
                Column {
                    ToggleRow(
                        "Paper trade my alerts",
                        "Places a simulated order for every BUY/SELL NOW alert, filled straight away. STRONG alerts are a heads-up and aren't traded. " +
                            "Half is booked at T1 and the stop moves to the entry; the rest exits at T2, the stop, " +
                            "or the 15:15 square-off. No real orders are ever sent.",
                        settings.paperTrading,
                    ) { v -> onChange { it.copy(paperTrading = v) } }
                    if (settings.paperTrading) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                            Text("Risk per trade", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Shares are sized so a stop-loss costs about this much (max ₹2 lakh of stock per trade)",
                                style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(500, 1000, 2500, 5000).forEach { r ->
                                    GsFilterChip(settings.paperRisk == r, Fmt.inr(r.toDouble())) {
                                        onChange { it.copy(paperRisk = r) }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Text("Trades open at once", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Alerts past this limit still reach you, but aren't paper traded",
                                style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(3, 5, 8, 0).forEach { m ->
                                    GsFilterChip(settings.paperMaxOpen == m, if (m == 0) "No limit" else "$m") {
                                        onChange { it.copy(paperMaxOpen = m) }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Text("Capital limit", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Most stock held at once across all paper trades. Cash needed is about a fifth of this at 5× intraday margin, " +
                                    "more for stocks with less. A trade that doesn't fit is made smaller, or skipped if less than half fits",
                                style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(200_000, 300_000, 500_000, 0).forEach { m ->
                                    GsFilterChip(settings.paperMaxExposure == m, if (m == 0) "No limit" else "₹${m / 100_000}L") {
                                        onChange { it.copy(paperMaxExposure = m) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            GsCard(onClick = {
                runCatching {
                    context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }) {
                Column(Modifier.padding(14.dp)) {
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
                Column(Modifier.padding(14.dp)) {
                    Text("Data", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "With live mode on, intraday prices stream from Angel One and the scan runs the moment each 5-minute candle closes. " +
                            "Otherwise prices come from Yahoo Finance and can lag NSE by up to 15 minutes. " +
                            "Universe, golden-cross and chart history use Yahoo's daily candles. Everything runs on your phone — there's no server.",
                        style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Strategy", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Same rules as the GoldenSnitch web app: momentum scanner v3 (no-trade window 09:15–09:30, volume ≥ 1.5× gate, RSI 20–80, pullback → trigger state machine) and the 50/200-day golden cross. The app also skips buys with RSI above 65.",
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
            .padding(horizontal = 14.dp, vertical = 12.dp),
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

@Composable
private fun ScannerStatus(live: LiveStatus) {
    val gs = LocalGs.current
    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
        val source = if (live.state == LiveState.OFF) "" else if (live.isYahoo) " · Yahoo" else " · Angel One"
        Text("Status: ${if (live.isYahoo && live.state == LiveState.LIVE) "On" else live.state.label}$source", style = MaterialTheme.typography.titleSmall)
        val detail = buildList {
            if (live.state == LiveState.OFF) add("Starts at 09:00 on the next trading day, or when you open the app in market hours")
            else if (live.message.isNotBlank()) add(live.message)
            if (live.lastTickMs > 0 && !live.isYahoo) add("last price ${Ist.hhmm(live.lastTickMs)}")
            if (live.lastScanMs > 0) add("last scan ${Ist.hhmm(live.lastScanMs)}")
        }.joinToString(" · ")
        if (detail.isNotEmpty()) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = gs.muted)
        }
    }
}

@Composable
private fun AngelCard(
    creds: AngelCreds?,
    check: String?,
    liveMode: Boolean,
    live: LiveStatus,
    onLiveMode: (Boolean) -> Unit,
    onSave: (AngelCreds) -> Unit,
    onTest: () -> Unit,
    onClear: () -> Unit,
) {
    val gs = LocalGs.current
    var editing by rememberSaveable { mutableStateOf(false) }
    val hasCreds = creds?.complete == true

    GsCard {
        Column {
            if (!hasCreds || editing) {
                AngelForm(
                    initial = creds,
                    onSave = { onSave(it); editing = false },
                    onCancel = if (hasCreds) ({ editing = false }) else null,
                )
            } else {
                Column(Modifier.padding(14.dp)) {
                    Text("Angel One · ${creds!!.clientCode.uppercase()}", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "PIN, API key and TOTP secret are stored encrypted with this phone's hardware key.",
                        style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    )
                    if (check != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            check, style = MaterialTheme.typography.bodySmall,
                            color = when {
                                check.startsWith("✓") -> gs.up
                                check.startsWith("✗") -> gs.down
                                else -> gs.muted
                            },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onTest) { Text("Test login") }
                        TextButton(onClick = { editing = true }) { Text("Edit") }
                        TextButton(onClick = onClear) { Text("Remove") }
                    }
                }
                Divider()
                ToggleRow(
                    "Live mode in market hours",
                    "Streams Angel One's real-time prices from 09:00 on weekdays and scans at every 5-minute candle close until 14:45 (no new entries after that), instead of Yahoo's delayed candles. " +
                        "Shows an ongoing notification while it runs.",
                    liveMode,
                    onLiveMode,
                )
            }
        }
    }
}

@Composable
private fun AngelForm(initial: AngelCreds?, onSave: (AngelCreds) -> Unit, onCancel: (() -> Unit)?) {
    val gs = LocalGs.current
    var client by rememberSaveable { mutableStateOf(initial?.clientCode.orEmpty()) }
    var pin by rememberSaveable { mutableStateOf(initial?.pin.orEmpty()) }
    var apiKey by rememberSaveable { mutableStateOf(initial?.apiKey.orEmpty()) }
    var totp by rememberSaveable { mutableStateOf(initial?.totpSecret.orEmpty()) }
    val creds = AngelCreds(client, pin, apiKey, totp)

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Connect Angel One for live prices", style = MaterialTheme.typography.titleSmall)
        Text(
            "Free SmartAPI market data. Create an API key at smartapi.angelone.in, and enable TOTP there to get the secret " +
                "(the text key under the QR code). Market data needs no static IP.",
            style = MaterialTheme.typography.bodySmall, color = gs.muted,
        )
        OutlinedTextField(
            value = client, onValueChange = { client = it.trim() }, label = { Text("Client code") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = pin, onValueChange = { pin = it.trim() }, label = { Text("MPIN") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        )
        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it.trim() }, label = { Text("SmartAPI key") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = totp, onValueChange = { totp = it.trim() }, label = { Text("TOTP secret") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { onSave(creds) }, enabled = creds.complete, modifier = Modifier.weight(1f)) {
                Text("Save & test login")
            }
            if (onCancel != null) OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
