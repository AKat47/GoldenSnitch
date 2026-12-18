package com.akat47.goldensnitch.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.data.AlertItem
import com.akat47.goldensnitch.engine.Ist

@Composable
fun AlertsScreen(
    alerts: List<AlertItem>,
    notificationsAllowed: Boolean,
    backgroundOn: Boolean,
    now: Long,
    onAllowNotifications: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpen: (AlertItem) -> Unit,
    onClear: () -> Unit,
    contentPadding: PaddingValues,
) {
    val gs = LocalGs.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { ScreenHeader("Alerts", "Every notification the app has sent you") }

        if (!notificationsAllowed) {
            item {
                GsCard(accent = gs.gold) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Notifications are off", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Allow notifications to hear about STRONG signals, BUY/SELL triggers and fresh golden crosses.",
                            style = MaterialTheme.typography.bodyMedium, color = gs.muted,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onAllowNotifications, modifier = Modifier.fillMaxWidth()) { Text("Allow notifications") }
                    }
                }
            }
        } else if (!backgroundOn) {
            item {
                GsCard {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Background scanning is off — you'll only get alerts while the app is open.",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenSettings) { Text("Settings") }
                    }
                }
            }
        }

        if (alerts.isEmpty()) {
            item {
                EmptyState(
                    "🔔", "No alerts yet",
                    "During market hours you'll be notified when a stock turns STRONG (score 80+) or its entry triggers. Golden crosses are checked after 4 PM.",
                )
            }
        } else {
            item {
                SectionTitle("Recent") {
                    TextButton(onClick = onClear) { Text("Clear") }
                }
            }
            items(alerts, key = { "${it.atMs}-${it.title}" }) { a -> AlertCard(a, now) { onOpen(a) } }
        }
    }
}

@Composable
private fun AlertCard(a: AlertItem, now: Long, onClick: () -> Unit) {
    val gs = LocalGs.current
    val (tag, color) = when (a.kind) {
        "golden" -> "Golden cross" to gs.gold
        "nearing" -> "Nearing cross" to gs.gold
        "intraday" -> "Intraday" to gs.info
        else -> "Info" to gs.muted
    }
    GsCard(onClick = onClick) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(6.dp))
                Text(tag, style = MaterialTheme.typography.labelMedium, color = color)
                Spacer(Modifier.weight(1f))
                Text(
                    "${Ist.dayMonth(a.atMs)} ${Ist.hhmm(a.atMs)}",
                    style = MaterialTheme.typography.labelMedium, color = gs.muted,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(a.title, style = MaterialTheme.typography.titleSmall)
            Text(a.body, style = MaterialTheme.typography.bodySmall.merge(Numbers), color = gs.muted)
        }
    }
}
