package com.akat47.goldensnitch

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.akat47.goldensnitch.paper.PaperExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akat47.goldensnitch.data.PlanStatus
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.notify.Notifier
import com.akat47.goldensnitch.ui.AlertsScreen
import com.akat47.goldensnitch.ui.Detail
import com.akat47.goldensnitch.ui.DetailSheet
import com.akat47.goldensnitch.ui.GoldenScreen
import com.akat47.goldensnitch.ui.GoldenSnitchTheme
import com.akat47.goldensnitch.ui.IntradayScreen
import com.akat47.goldensnitch.ui.LocalGs
import com.akat47.goldensnitch.ui.NearingScreen
import com.akat47.goldensnitch.ui.PaperDetailSheet
import com.akat47.goldensnitch.ui.PaperScreen
import com.akat47.goldensnitch.ui.SettingsScreen

enum class Tab(val key: String, val label: String) {
    INTRADAY("intraday", "Intraday"),
    GOLDEN("golden", "Golden"),
    NEARING("nearing", "Nearing"),
    PAPER("paper", "Paper"),
    ALERTS("alerts", "Alerts"),
    SETTINGS("settings", "Settings");

    companion object {
        fun from(key: String?) = entries.firstOrNull { it.key == key }
    }
}

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    /** Tab / ticker requested by a notification tap. */
    private val requested = mutableStateOf<Pair<Tab, String?>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            GoldenSnitchTheme {
                App(vm, requested.value) { requested.value = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground(true)
    }

    override fun onStop() {
        vm.onForeground(false)
        super.onStop()
    }

    private fun handleIntent(intent: Intent?) {
        val tab = Tab.from(intent?.getStringExtra(Notifier.EXTRA_TAB)) ?: return
        requested.value = tab to intent?.getStringExtra(Notifier.EXTRA_TICKER)
    }
}

@Composable
private fun App(vm: MainViewModel, request: Pair<Tab, String?>?, onRequestHandled: () -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val universe by vm.universe.collectAsStateWithLifecycle()
    val intraday by vm.intraday.collectAsStateWithLifecycle()
    val golden by vm.golden.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val paper by vm.paper.collectAsStateWithLifecycle()
    val intradayJob by vm.intradayJob.collectAsStateWithLifecycle()
    val goldenJob by vm.goldenJob.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val now by vm.clock.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val angel by vm.angelCreds.collectAsStateWithLifecycle()
    val angelCheck by vm.angelCheck.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(Tab.INTRADAY) }
    var detail by remember { mutableStateOf<Detail?>(null) }
    var paperOpen by remember { mutableStateOf<String?>(null) }   // id of the paper trade shown
    var exporting by remember { mutableStateOf(false) }
    var backtestProgress by remember { mutableStateOf<String?>(null) }
    val exportScope = rememberCoroutineScope()
    val activityContext = LocalContext.current
    /** A signal with its scan time and whether its plan still stands. */
    fun signalDetail(s: IntradaySignal): Detail.Signal {
        val scan = intraday
        return Detail.Signal(s, scan?.planStatus(s, now) ?: PlanStatus.ACTIVE, scan?.atMs)
    }
    var notificationsAllowed by remember { mutableStateOf(Notifier.enabled(context)) }
    var seenAlerts by rememberSaveable { mutableStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = Notifier.enabled(context)
    }
    val askNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.hasPermission(context)) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Permission granted but notifications blocked in system settings
            context.startActivity(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    }

    // Ask once on first launch (Android 13+).
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.hasPermission(context)) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(now) { notificationsAllowed = Notifier.enabled(context) }

    // Notification tap → switch tab and open the stock if we have it.
    LaunchedEffect(request) {
        val r = request ?: return@LaunchedEffect
        tab = r.first
        val ticker = r.second
        if (ticker != null && r.first == Tab.PAPER) {
            paper.firstOrNull { it.ticker == ticker }?.let { paperOpen = it.id }
        } else if (ticker != null && r.first == Tab.NEARING) {
            golden?.results?.firstOrNull { it.ticker == ticker }?.let { detail = Detail.Cross(it, nearing = true) }
        } else if (ticker != null) {
            intraday?.signals?.firstOrNull { it.ticker == ticker }?.let { detail = signalDetail(it) }
                ?: golden?.results?.firstOrNull { it.ticker == ticker }?.let { detail = Detail.Cross(it) }
        }
        onRequestHandled()
    }
    LaunchedEffect(tab, alerts.size) { if (tab == Tab.ALERTS) seenAlerts = alerts.size }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.consumeMessage()
    }

    AppScaffold(tab, unread = alerts.size - seenAlerts, onTab = { tab = it }, snackbar = snackbar) { padding ->
        Box(Modifier.fillMaxSize()) {
            when (tab) {
                Tab.INTRADAY -> IntradayScreen(
                    universe = universe,
                    scan = intraday,
                    job = intradayJob,
                    now = now,
                    autoScan = settings.autoScan,
                    onBuildUniverse = vm::buildUniverse,
                    onScan = vm::scanIntraday,
                    onCancel = vm::cancelIntraday,
                    onOpen = { detail = signalDetail(it) },
                    contentPadding = padding,
                    live = live,
                )
                Tab.GOLDEN -> GoldenScreen(
                    scan = golden,
                    job = goldenJob,
                    now = now,
                    onScan = vm::scanGolden,
                    onCancel = vm::cancelGolden,
                    onOpen = { detail = Detail.Cross(it) },
                    contentPadding = padding,
                )
                Tab.NEARING -> NearingScreen(
                    scan = golden,
                    job = goldenJob,
                    now = now,
                    onScan = vm::scanGolden,
                    onCancel = vm::cancelGolden,
                    onOpen = { detail = Detail.Cross(it, nearing = true) },
                    contentPadding = padding,
                )
                Tab.ALERTS -> AlertsScreen(
                    alerts = alerts,
                    notificationsAllowed = notificationsAllowed,
                    backgroundOn = settings.background,
                    now = now,
                    onAllowNotifications = askNotifications,
                    onOpenSettings = { tab = Tab.SETTINGS },
                    onOpen = { a ->
                        val t = a.ticker
                        when (a.kind) {
                            "intraday" -> intraday?.signals?.firstOrNull { it.ticker == t }?.let { detail = signalDetail(it) }
                                ?: run { tab = Tab.INTRADAY }
                            "golden" -> golden?.results?.firstOrNull { it.ticker == t }?.let { detail = Detail.Cross(it) }
                                ?: run { tab = Tab.GOLDEN }
                            "nearing" -> golden?.results?.firstOrNull { it.ticker == t }?.let { detail = Detail.Cross(it, nearing = true) }
                                ?: run { tab = Tab.NEARING }
                        }
                    },
                    onClear = { vm.clearAlerts(); seenAlerts = 0 },
                    contentPadding = padding,
                )
                Tab.PAPER -> PaperScreen(
                    trades = paper,
                    now = now,
                    enabled = settings.paperTrading,
                    risk = settings.paperRisk,
                    onRefresh = vm::refreshPaper,
                    onClear = vm::clearPaper,
                    onOpenSettings = { tab = Tab.SETTINGS },
                    contentPadding = padding,
                    onOpen = { paperOpen = it.id },
                    exporting = exporting,
                    backtestProgress = backtestProgress,
                    onBacktest = {
                        backtestProgress = "Preparing backtest data…"
                        exportScope.launch {
                            try {
                                val file = PaperExport.buildBacktest(activityContext) { done, total ->
                                    backtestProgress = "Downloading candles: $done of $total stocks…"
                                }
                                activityContext.startActivity(PaperExport.shareIntent(activityContext, listOf(file)))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                vm.say("Couldn't export: ${e.message ?: "unknown error"}")
                            } finally {
                                backtestProgress = null
                            }
                        }
                    },
                    onExport = {
                        exporting = true
                        exportScope.launch {
                            try {
                                val files = PaperExport.build(activityContext)
                                activityContext.startActivity(PaperExport.shareIntent(activityContext, files))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                vm.say("Couldn't export: ${e.message ?: "unknown error"}")
                            } finally {
                                exporting = false
                            }
                        }
                    },
                )
                Tab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    notificationsAllowed = notificationsAllowed,
                    onChange = vm::updateSettings,
                    onAllowNotifications = askNotifications,
                    onTest = {
                        if (!notificationsAllowed) askNotifications() else vm.sendTestAlert()
                    },
                    contentPadding = padding,
                    angel = angel,
                    angelCheck = angelCheck,
                    live = live,
                    onSaveAngel = vm::saveAngel,
                    onTestAngel = vm::testAngel,
                    onClearAngel = vm::clearAngel,
                )
            }
        }
    }

    paperOpen?.let { id ->
        // Looked up on every update, so a fill or exit shows while the sheet is open.
        paper.firstOrNull { it.id == id }?.let { t ->
            PaperDetailSheet(
                trade = t,
                loadQuote = { vm.quote(it) },
                loadHistory = { vm.history(it, true) },
                onDismiss = { paperOpen = null },
            )
        }
    }

    detail?.let { d ->
        // Re-check while the sheet is open: a plan expires at 15:30 even if you're looking at it.
        val scan = intraday
        val shown = if (d is Detail.Signal && scan != null && scan.atMs == d.asOfMs) d.copy(status = scan.planStatus(d.s, now)) else d
        DetailSheet(shown, loadHistory = { t, intra -> vm.history(t, intra) }, onDismiss = { detail = null })
    }
}

/** Bottom-nav shell, separate from state so screenshot tests can render it. */
@Composable
fun AppScaffold(
    tab: Tab,
    unread: Int,
    onTab: (Tab) -> Unit,
    snackbar: SnackbarHostState? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        bottomBar = {
            Column {
            HorizontalDivider(color = LocalGs.current.cardBorder)
            NavigationBar(containerColor = LocalGs.current.card, tonalElevation = 0.dp) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { onTab(t) },
                        label = { Text(t.label, style = MaterialTheme.typography.labelSmall) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            unselectedIconColor = LocalGs.current.muted,
                            unselectedTextColor = LocalGs.current.muted,
                        ),
                        icon = {
                            when (t) {
                                Tab.INTRADAY -> Icon(painterResource(R.drawable.ic_trending), contentDescription = null)
                                Tab.GOLDEN -> Icon(Icons.Filled.Star, contentDescription = null)
                                Tab.NEARING -> Icon(Icons.Filled.DateRange, contentDescription = null)
                                Tab.PAPER -> Icon(Icons.Filled.Create, contentDescription = null)
                                Tab.ALERTS -> BadgedBox(badge = {
                                    if (unread > 0 && tab != Tab.ALERTS) Badge { Text(if (unread > 9) "9+" else unread.toString()) }
                                }) { Icon(Icons.Filled.Notifications, contentDescription = null) }
                                Tab.SETTINGS -> Icon(Icons.Filled.Settings, contentDescription = null)
                            }
                        },
                    )
                }
            }
            }
        },
        content = content,
    )
}
