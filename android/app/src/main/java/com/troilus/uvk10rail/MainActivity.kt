package com.troilus.uvk10rail

import android.Manifest
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Train
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private enum class Transport { BLE, USB }

private sealed class LinkState {
    object Disconnected : LinkState()
    data class Connecting(val transport: Transport) : LinkState()
    data class Connected(
        val transport: Transport,
        val name: String,
        val version: String = ""
    ) : LinkState()
    data class Error(val message: String) : LinkState()
}

private data class RailField(val key: String, val value: String)

/** Map recenter request.  seq guards against re-centering on every recomposition. */
private data class MapCenter(val lat: Double, val lon: Double, val seq: Int)

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
/** Card header / long-press dialog: the date matters when the list spans days. */
private val cardTimeFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault())

private const val KEY_LAST_UPDATE_CHECK = "update_last_check"
private const val KEY_PROMPTED_UPDATE = "update_prompted_code"
private const val UPDATE_CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L

/** 0 B / 512 KB / 3.4 MB for the map cache line. */
internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
}

/** POST_NOTIFICATIONS is only a runtime permission from Android 13. */
private fun notifyPermissionGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED

/** Great-circle distance in km between two WGS-84 points. */
private fun distanceKmBetween(
    lat1: Double, lon1: Double, lat2: Double, lon2: Double
): Double {
    val r = 6371.0088
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2) * sin(dLon / 2)
    return r * 2 * atan2(sqrt(a), sqrt(1 - a))
}

class MainActivity : ComponentActivity() {

    private lateinit var ble: BleManager
    private lateinit var usb: UsbRailLink
    private lateinit var repo: RailRepository
    private lateinit var trainRepo: TrainRepository
    private lateinit var settings: SettingsStore
    private lateinit var achievements: AchievementEngine
    private lateinit var location: LocationTracker
    private lateinit var usbManager: UsbManager

    private val scannedDevices = mutableStateListOf<Pair<String, BluetoothDevice>>()
    private val usbDevices = mutableStateListOf<UsbDevice>()
    private val showBleDialog = mutableStateOf(false)
    private val showUsbDialog = mutableStateOf(false)
    /** Last USB radio the operator connected; the tool pages reopen it. */
    private val toolDevice = mutableStateOf<UsbDevice?>(null)
    private val pendingDelete = mutableStateOf<RailRecord?>(null)
    /** Card whose long-press menu is open. */
    private val pendingAction = mutableStateOf<RailRecord?>(null)
    /** Release offered by the update dialog (null = no dialog). */
    private val updateInfo = mutableStateOf<AppUpdate?>(null)
    private val checkingUpdate = mutableStateOf(false)

    private val linkState = MutableStateFlow<LinkState>(LinkState.Disconnected)
    private val activeTransport = MutableStateFlow<Transport?>(null)
    /** True while a tool page owns the K-head BLE bridge: the receive loop
     *  keeps the GATT connection but stops polling until it is cleared. */
    @Volatile private var bleToolsPaused = false
    /** Kept in a flow so Settings updates after the operator returns from the
     *  system notification page (onResume refreshes it). */
    private val notifyPermission = MutableStateFlow(false)
    private var pendingUsb: UsbDevice? = null

    private fun usbPermissionAction(): String = "$packageName.USB_PERMISSION"

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan()
        else toast("需要蓝牙权限才能连接电台")
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) location.start()
        else toast("未授权定位，地图不会自动居中")
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        settings.setNotifyEnabled(granted)
        if (!granted) toast("未授予通知权限，车次不会推送")
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                usbPermissionAction() -> {
                    val granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED, false
                    )
                    val device = getUsbDevice(intent) ?: pendingUsb
                    pendingUsb = null
                    if (granted && device != null) {
                        connectUsbNow(device)
                    } else {
                        linkState.value = LinkState.Error("USB 权限被拒绝")
                        activeTransport.value = null
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refreshUsbDevices()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    refreshUsbDevices()
                    if (activeTransport.value == Transport.USB) {
                        activeTransport.value = null
                        usb.disconnect()
                        linkState.value = LinkState.Disconnected
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        ble = BleManager(applicationContext)
        usb = UsbRailLink(applicationContext)
        repo = RailRepository(applicationContext)
        trainRepo = TrainRepository(applicationContext)
        settings = SettingsStore(applicationContext)
        achievements = AchievementEngine(applicationContext, trainRepo)
        /* Fold the cards already on disk into the achievement stats once,
         * then keep counting every page the repository parses. */
        achievements.ensureBackfilled(repo.records.value)
        lifecycleScope.launch {
            repo.railEvents.collect { achievements.onEvent(it) }
        }
        lifecycleScope.launch {
            achievements.unlockEvents.collect { def ->
                toast("🏆 解锁成就：${def.name}")
            }
        }
        /* Timetable (bureau / running time / total km) is folded in once per
         * downloaded data version, including after a data update. */
        lifecycleScope.launch {
            trainRepo.status.collect {
                achievements.ensureTimetableBackfill(repo.records.value)
            }
        }
        location = LocationTracker(applicationContext)
        notifyPermission.value = notifyPermissionGranted(this)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        /* Before any map view exists: Settings shows the cache size even when
         * the operator has not opened the map tab yet. */
        TileStore.init(applicationContext)
        /* Restore the last map view (center/zoom) across process restarts. */
        MapCameraState.load(applicationContext)
        /* Tiles switched from 256 px to 256 dp: keep the same visible area. */
        MapCameraState.migrateForDensity(
            applicationContext, resources.displayMetrics.density
        )

        registerUsbReceiver()
        refreshUsbDevices()
        if (location.hasPermission()) location.start()
        collectFlows()

        setContent {
            LbjTheme {
                val link by linkState.collectAsState()
                val showRawOnly by settings.showRawOnly.collectAsState()
                val railOverlay by settings.railOverlay.collectAsState()
                val showDebug by settings.showDebug.collectAsState()
                val mapLabelSizeSp by settings.mapLabelSizeSp.collectAsState()
                val mapTextScale by settings.mapTextScale.collectAsState()
                val notifyEnabled by settings.notifyEnabled.collectAsState()
                val notifyNewOnly by settings.notifyNewOnly.collectAsState()
                val notifyKeywordOnly by settings.notifyKeywordOnly.collectAsState()
                val notifyKeywords by settings.notifyKeywords.collectAsState()
                val notifyPerm by notifyPermission.collectAsState()
                val radioModel by settings.radioModel.collectAsState()
                val achvProfile by achievements.profile.collectAsState()
                val fix by location.fix.collectAsState()
                val checking by checkingUpdate

                RailScreen(
                    repo = repo,
                    trainRepo = trainRepo,
                    achievements = achievements,
                    userName = achvProfile.name,
                    userId = achvProfile.owner,
                    onSaveUserName = { achievements.setUserName(it) },
                    onRegenerateId = { achievements.regenerateOwner() },
                    linkState = link,
                    showRawOnly = showRawOnly,
                    railOverlay = railOverlay,
                    showDebug = showDebug,
                    mapLabelSizeSp = mapLabelSizeSp,
                    mapTextScale = mapTextScale,
                    notifyEnabled = notifyEnabled,
                    notifyNewOnly = notifyNewOnly,
                    notifyKeywordOnly = notifyKeywordOnly,
                    notifyKeywords = notifyKeywords,
                    notifyPermission = notifyPerm,
                    radioModel = radioModel,
                    toolDevice = toolDevice.value,
                    bleManager = ble,
                    toolBleReady = (link as? LinkState.Connected)
                        ?.let { it.transport == Transport.BLE } == true &&
                        ble.dialect == BleManager.Dialect.K1_ADAPTER,
                    onToolPrepare = ::prepareToolLink,
                    onToolFinished = ::finishToolLink,
                    checkingUpdate = checking,
                    bleDevices = scannedDevices.toList(),
                    usbDevices = usbDevices.toList(),
                    showBleDialog = showBleDialog.value,
                    showUsbDialog = showUsbDialog.value,
                    pendingDelete = pendingDelete.value,
                    pendingAction = pendingAction.value,
                    userFix = fix,
                    onOpenBle = ::openBleDialog,
                    onOpenUsb = {
                        refreshUsbDevices()
                        showUsbDialog.value = true
                    },
                    onDismissBle = {
                        showBleDialog.value = false
                        ble.stopScan()
                    },
                    onDismissUsb = { showUsbDialog.value = false },
                    onConnectBle = ::connectBle,
                    onConnectUsb = ::connectUsb,
                    onDisconnect = ::disconnectActive,
                    onToggleRawOnly = { settings.setShowRawOnly(it) },
                    onToggleRailOverlay = { settings.setRailOverlay(it) },
                    onToggleDebug = { settings.setShowDebug(it) },
                    onToggleNotify = ::requestNotify,
                    onToggleNotifyNewOnly = { settings.setNotifyNewOnly(it) },
                    onToggleNotifyKeywordOnly = { settings.setNotifyKeywordOnly(it) },
                    onAddNotifyKeyword = { field, text -> settings.addNotifyKeyword(field, text) },
                    onRemoveNotifyKeyword = { settings.removeNotifyKeyword(it) },
                    onRadioModel = { settings.setRadioModel(it) },
                    onLabelSize = { settings.setMapLabelSizeSp(it) },
                    onTextScale = { settings.setMapTextScale(it) },
                    onCheckUpdate = { checkForUpdate(manual = true) },
                    onFeedback = ::sendFeedback,
                    onClear = { repo.clear() },
                    onCardLongPress = { pendingAction.value = it },
                    onToggleFavorite = { repo.toggleFavorite(it.id) },
                    onDismissAction = { pendingAction.value = null },
                    onDeleteRequest = { pendingDelete.value = it },
                    onDeleteConfirm = {
                        pendingDelete.value?.let { repo.delete(it.id) }
                        pendingDelete.value = null
                    },
                    onDeleteCancel = { pendingDelete.value = null },
                    onRequestLocation = ::ensureLocation
                )

                val upd = updateInfo.value
                if (upd != null) {
                    AlertDialog(
                        onDismissRequest = { updateInfo.value = null },
                        title = { Text("发现新版本 ${upd.version}") },
                        text = {
                            Column {
                                Text(
                                    "当前版本 ${BuildConfig.VERSION_NAME}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                if (upd.notes.isEmpty()) {
                                    Text(
                                        "建议更新到最新版本。",
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                } else {
                                    Spacer(Modifier.height(8.dp))
                                    upd.notes.forEach { note ->
                                        Text("· $note", fontSize = 13.sp)
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                openUpdate(upd.url)
                                updateInfo.value = null
                            }) { Text("下载") }
                        },
                        dismissButton = {
                            TextButton(onClick = { updateInfo.value = null }) {
                                Text("稍后")
                            }
                        }
                    )
                }
            }
        }

        lifecycleScope.launch {
            delay(1500)
            checkForUpdate(manual = false)
        }
    }

    override fun onResume() {
        super.onResume()
        notifyPermission.value = notifyPermissionGranted(this)
        refreshUsbDevices()
        /* If the user granted location in system settings and came back, start
         * tracking here; cards received earlier then get their distance. */
        if (location.hasPermission()) location.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshUsbDevices()
    }

    override fun onDestroy() {
        try { unregisterReceiver(usbReceiver) } catch (_: Exception) { }
        location.stop()
        usb.close()
        trainRepo.close()
        ble.disconnect()
        super.onDestroy()
    }

    private fun collectFlows() {
        lifecycleScope.launch {
            ble.frames.collect { f ->
                when (f.cmd) {
                    BleProtocol.IND_RAIL_PUSH, BleProtocol.REP_RAIL_POLL -> {
                        repo.ingest(
                            BleProtocol.parseRailBody(f.body),
                            transport = if (f.cmd == BleProtocol.IND_RAIL_PUSH) "BLE推" else "BLE轮",
                            cmd = f.cmd,
                            push = f.cmd == BleProtocol.IND_RAIL_PUSH
                        )
                    }
                    BleProtocol.REP_HANDSHAKE -> {
                        /* Late 0x02BD (after the handshake wait): fill in the
                         * firmware version on the connected banner. */
                        val v = BleProtocol.versionOfBody(f.body)
                        val s = linkState.value
                        if (v.isNotEmpty() && s is LinkState.Connected &&
                            s.transport == Transport.BLE && s.version != v
                        ) {
                            linkState.value = s.copy(version = v)
                        }
                        RailDebug.log("BLE", "← 0x02BD ${f.body.size}B “$v”")
                    }
                    UvVcpProtocol.REP_DEV_INFO -> {
                        /* K-head bridge: 0x0515 carries the K1/K5 version. */
                        val v = UvVcpProtocol.versionOf(f.body)
                        val s = linkState.value
                        if (s is LinkState.Connected && s.transport == Transport.BLE) {
                            linkState.value = s.copy(version = v)
                        }
                        RailDebug.log("BLE", "← 0x0515 ${f.body.size}B “$v”")
                    }
                    else -> RailDebug.log(
                        "BLE",
                        "← 未处理命令 0x%04X ${f.body.size}B".format(Locale.US, f.cmd)
                    )
                }
            }
        }
        lifecycleScope.launch {
            usb.bodies.collect {
                repo.ingest(
                    it.body,
                    transport = if (it.push) "USB推" else "USB轮",
                    cmd = 0x0741,
                    push = it.push
                )
            }
        }
        lifecycleScope.launch {
            ble.state.collect { s ->
                if (activeTransport.value == Transport.BLE) {
                    when (s) {
                        is BleManager.BleState.Error -> {
                            linkState.value = LinkState.Error(s.message)
                            activeTransport.value = null
                        }
                        is BleManager.BleState.Disconnected -> {
                            if (linkState.value !is LinkState.Error) {
                                linkState.value = LinkState.Disconnected
                            }
                            activeTransport.value = null
                        }
                        else -> { }
                    }
                }
            }
        }
        lifecycleScope.launch {
            usb.state.collect { s ->
                if (activeTransport.value == Transport.USB) {
                    when (s) {
                        is UsbRailLink.UsbState.Connected -> {
                            linkState.value = LinkState.Connected(
                                Transport.USB, s.deviceName, s.version
                            )
                        }
                        is UsbRailLink.UsbState.Error -> {
                            linkState.value = LinkState.Error(s.message)
                            activeTransport.value = null
                        }
                        is UsbRailLink.UsbState.Disconnected -> {
                            if (linkState.value !is LinkState.Error) {
                                linkState.value = LinkState.Disconnected
                            }
                            activeTransport.value = null
                        }
                        else -> { }
                    }
                }
            }
        }
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(usbPermissionAction())
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun refreshUsbDevices() {
        val list = usb.devices().filter { usb.looksLikeSerial(it) }
        usbDevices.clear()
        usbDevices.addAll(list)
    }

    /** Auto check at most every 12 h; manual always.  A new version prompts
     *  once per versionCode unless the operator taps 检查更新 themselves. */
    private fun checkForUpdate(manual: Boolean) {
        if (checkingUpdate.value) return
        val prefs = getSharedPreferences("lbj_companion", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L) <
            UPDATE_CHECK_INTERVAL_MS
        ) return
        checkingUpdate.value = true
        lifecycleScope.launch {
            val info = UpdateChecker.fetch()
            checkingUpdate.value = false
            prefs.edit()
                .putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis())
                .apply()
            if (info == null) {
                if (manual) toast("检查更新失败，请稍后重试")
                return@launch
            }
            if (info.versionCode <= BuildConfig.VERSION_CODE) {
                if (manual) toast("当前已是最新版")
                return@launch
            }
            if (!manual && prefs.getInt(KEY_PROMPTED_UPDATE, 0) >= info.versionCode) {
                return@launch
            }
            prefs.edit().putInt(KEY_PROMPTED_UPDATE, info.versionCode).apply()
            updateInfo.value = info
        }
    }

    private fun openUpdate(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            toast("无法打开下载链接")
        }
    }

    /** Feedback mail: blank body, just the recipient and a versioned subject. */
    private fun sendFeedback() {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:troilus@outlook.com")
            putExtra(Intent.EXTRA_SUBJECT, "LBJ固件伴侣 ${BuildConfig.VERSION_NAME} 反馈")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("email", "troilus@outlook.com"))
            toast("未找到邮件应用，地址已复制：troilus@outlook.com")
        }
    }

    /** Enabling the switch asks for POST_NOTIFICATIONS first on Android 13+. */
    private fun requestNotify(on: Boolean) {
        if (!on) {
            settings.setNotifyEnabled(false)
            return
        }
        if (notifyPermissionGranted(this)) {
            settings.setNotifyEnabled(true)
        } else {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openBleDialog() {
        val needed = ble.requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            blePermissionLauncher.launch(needed.toTypedArray())
        } else {
            startScan()
        }
    }

    private fun startScan() {
        showBleDialog.value = true
        scannedDevices.clear()
        ble.startScan { dev ->
            val name = try { dev.name ?: "未知设备" } catch (_: Exception) { "未知设备" }
            val address = try { dev.address } catch (_: Exception) { name }
            if (scannedDevices.none { it.second.address == address } &&
                scannedDevices.size < 30
            ) {
                scannedDevices.add(name to dev)
            }
        }
    }

    private fun connectBle(device: BluetoothDevice) {
        showBleDialog.value = false
        ble.stopScan()
        activeTransport.value = null
        bleToolsPaused = false
        usb.disconnect()
        val name = try { device.name ?: "蓝牙电台" } catch (_: Exception) { "蓝牙电台" }
        ble.connect(device)
        activeTransport.value = Transport.BLE
        linkState.value = LinkState.Connecting(Transport.BLE)

        lifecycleScope.launch {
            val result = withTimeoutOrNull(15_000) {
                ble.state.first {
                    it is BleManager.BleState.Connected ||
                    it is BleManager.BleState.Error
                }
            }
            when (result) {
                is BleManager.BleState.Connected -> {
                    if (ble.dialect == BleManager.Dialect.K1_ADAPTER) {
                        runK1BleSession(name)
                    } else {
                        /* K10 Pro built-in BLE: 0x0744 push is primary and the
                         * 2 s 0x0740 poll is only the catch-up fallback, same
                         * as the iOS app.  The handshake carries the clock and
                         * returns the firmware version. */
                        var version = ""
                        var lastError = ""
                        for (attempt in 0 until 3) {
                            try {
                                version = ble.k10Handshake()
                                if (version.isNotEmpty()) break
                                lastError = "回复无版本串"
                            } catch (e: Exception) {
                                lastError = e.message ?: e.javaClass.simpleName
                            }
                            RailDebug.log(
                                "BLE",
                                "K10 握手第 ${attempt + 1} 次失败：$lastError"
                            )
                            if (attempt < 2) delay(300)
                        }
                        RailDebug.log(
                            "BLE",
                            "K10 握手${if (version.isNotEmpty()) "成功：$version" else "失败：$lastError"}"
                        )
                        linkState.value = LinkState.Connected(Transport.BLE, name, version)
                        while (activeTransport.value == Transport.BLE &&
                            ble.state.value is BleManager.BleState.Connected
                        ) {
                            delay(2000)
                            try { ble.pollRail() } catch (_: Exception) { }
                        }
                        if (activeTransport.value == Transport.BLE) {
                            activeTransport.value = null
                            linkState.value = LinkState.Disconnected
                        }
                    }
                }
                is BleManager.BleState.Error -> {
                    linkState.value = LinkState.Error(result.message)
                    activeTransport.value = null
                }
                else -> {
                    linkState.value = LinkState.Error("蓝牙连接超时")
                    activeTransport.value = null
                }
            }
        }
    }

    /** K-head BLE bridge session: 0x0514 once, then a 200 ms 0x0740 poll.
     *  The K-head UART never pushes, so every 0x0741 is a poll reply. */
    private suspend fun CoroutineScope.runK1BleSession(name: String) {
        linkState.value = LinkState.Connected(Transport.BLE, "$name · K 头适配器")
        val ae10Ok = try {
            /* Read AE10 first; the bridge may already be at 38400.  A failed
             * write is not fatal: the handshake below proves whether the
             * bridge forwards. */
            ble.prepareK1Link()
        } catch (_: Exception) {
            false
        }
        if (!ae10Ok) RailDebug.log("BLE", "AE10 写入失败，继续尝试握手")
        /* Subscribe after AE10 setup but before 0x0514: frames has no replay. */
        val firstFrame = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(4000) {
                ble.frames.first {
                    it.cmd == UvVcpProtocol.REP_DEV_INFO ||
                        it.cmd == BleProtocol.REP_RAIL_POLL ||
                        it.cmd == BleProtocol.IND_RAIL_PUSH
                }
            }
        }
        try { ble.handshake() } catch (_: Exception) { }
        if (firstFrame.await() == null) {
            linkState.value = LinkState.Error(
                if (!ae10Ok)
                    "K 头适配器 AE10 写入失败且无回复：确认适配器已插好"
                else
                    "K 头适配器无回复：确认适配器已插好")
            activeTransport.value = null
            ble.disconnect()
            return
        }
        var lastHandshake = System.currentTimeMillis()
        while (activeTransport.value == Transport.BLE &&
            ble.state.value is BleManager.BleState.Connected
        ) {
            if (bleToolsPaused) {
                /* A tool page owns the link; do not write polls or re-handshake. */
                lastHandshake = System.currentTimeMillis()
                delay(100)
                continue
            }
            val before = ble.lastFrameMs
            val cycleStart = System.currentTimeMillis()
            try { ble.pollRailQuiet() } catch (_: Exception) { }
            /* Wait up to 150 ms for this poll's reply, then pad the cycle to
             * 200 ms: at 38400 a 152 B reply takes ~40 ms (158 ms at 9600),
             * so a blind 200 ms write could overlap the previous frame. */
            val deadline = cycleStart + 150
            while (System.currentTimeMillis() < deadline && ble.lastFrameMs == before) {
                delay(10)
            }
            val now = System.currentTimeMillis()
            if (now - ble.lastFrameMs > 2000 && now - lastHandshake > 3000) {
                try { ble.handshake() } catch (_: Exception) { }
                lastHandshake = now
                RailDebug.log("BLE", "→ 0x0514 重新握手（2 s 无回包）")
            }
            val spent = System.currentTimeMillis() - cycleStart
            if (spent < 200) delay(200 - spent)
        }
        if (activeTransport.value == Transport.BLE) {
            activeTransport.value = null
            linkState.value = LinkState.Disconnected
        }
    }

    private fun connectUsb(device: UsbDevice) {
        showUsbDialog.value = false
        if (!usbManager.hasPermission(device)) {
            pendingUsb = device
            linkState.value = LinkState.Connecting(Transport.USB)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val pi = PendingIntent.getBroadcast(
                this, 1,
                Intent(usbPermissionAction()).setPackage(packageName),
                flags
            )
            usbManager.requestPermission(device, pi)
            return
        }
        connectUsbNow(device)
    }

    private fun connectUsbNow(device: UsbDevice) {
        activeTransport.value = null
        ble.disconnect()
        toolDevice.value = device
        usb.connect(device)
        activeTransport.value = Transport.USB
        linkState.value = LinkState.Connecting(Transport.USB)
    }

    private fun disconnectActive() {
        bleToolsPaused = false
        val transport = activeTransport.value
        activeTransport.value = null
        when (transport) {
            Transport.BLE -> ble.disconnect()
            Transport.USB -> usb.disconnect()
            null -> { }
        }
        linkState.value = LinkState.Disconnected
    }

    /** Tool pages call this before opening their link: a USB receive session is
     *  disconnected, the K-head BLE bridge only has its poll paused. */
    private fun prepareToolLink() {
        if (activeTransport.value == Transport.BLE &&
            ble.dialect == BleManager.Dialect.K1_ADAPTER
        ) {
            bleToolsPaused = true
        } else {
            disconnectActive()
        }
    }

    /** Tool page left.  [keepLink] is false after BLE bootloader flashing: the
     *  radio is sitting in its bootloader, so drop the BLE link. */
    private fun finishToolLink(keepLink: Boolean) {
        if (!bleToolsPaused) return
        bleToolsPaused = false
        if (!keepLink) disconnectActive()
    }

    private fun ensureLocation() {
        if (location.hasPermission()) {
            location.start()
            return
        }
        val needed = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            locationPermissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun getUsbDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RailScreen(
    repo: RailRepository,
    trainRepo: TrainRepository,
    achievements: AchievementEngine,
    userName: String,
    userId: String,
    onSaveUserName: (String) -> Unit,
    onRegenerateId: () -> Unit,
    linkState: LinkState,
    showRawOnly: Boolean,
    railOverlay: Boolean,
    showDebug: Boolean,
    mapLabelSizeSp: Float,
    mapTextScale: Float,
    notifyEnabled: Boolean,
    notifyNewOnly: Boolean,
    notifyKeywordOnly: Boolean,
    notifyKeywords: List<NotifyKeyword>,
    notifyPermission: Boolean,
    radioModel: String,
    toolDevice: UsbDevice?,
    bleManager: BleManager,
    toolBleReady: Boolean,
    onToolPrepare: () -> Unit,
    onToolFinished: (Boolean) -> Unit,
    checkingUpdate: Boolean,
    bleDevices: List<Pair<String, BluetoothDevice>>,
    usbDevices: List<UsbDevice>,
    showBleDialog: Boolean,
    showUsbDialog: Boolean,
    pendingDelete: RailRecord?,
    pendingAction: RailRecord?,
    userFix: LocationTracker.Fix?,
    onOpenBle: () -> Unit,
    onOpenUsb: () -> Unit,
    onDismissBle: () -> Unit,
    onDismissUsb: () -> Unit,
    onConnectBle: (BluetoothDevice) -> Unit,
    onConnectUsb: (UsbDevice) -> Unit,
    onDisconnect: () -> Unit,
    onToggleRawOnly: (Boolean) -> Unit,
    onToggleRailOverlay: (Boolean) -> Unit,
    onToggleDebug: (Boolean) -> Unit,
    onToggleNotify: (Boolean) -> Unit,
    onToggleNotifyNewOnly: (Boolean) -> Unit,
    onToggleNotifyKeywordOnly: (Boolean) -> Unit,
    onAddNotifyKeyword: (KeywordField, String) -> Boolean,
    onRemoveNotifyKeyword: (NotifyKeyword) -> Unit,
    onRadioModel: (String) -> Unit,
    onLabelSize: (Float) -> Unit,
    onTextScale: (Float) -> Unit,
    onCheckUpdate: () -> Unit,
    onFeedback: () -> Unit,
    onClear: () -> Unit,
    onCardLongPress: (RailRecord) -> Unit,
    onToggleFavorite: (RailRecord) -> Unit,
    onDismissAction: () -> Unit,
    onDeleteRequest: (RailRecord) -> Unit,
    onDeleteConfirm: () -> Unit,
    onDeleteCancel: () -> Unit,
    onRequestLocation: () -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var locationAsked by rememberSaveable { mutableStateOf(false) }
    val records by repo.records.collectAsState()
    val version by repo.version.collectAsState()
    val lastAdded by repo.lastAdded.collectAsState()
    val debug by RailDebug.state.collectAsState()
    var mapCenter by remember { mutableStateOf<MapCenter?>(null) }
    var centerSeq by remember { mutableIntStateOf(0) }
    /* Record filter, include semantics: nothing ticked = no condition = the
     * whole list, each group is an OR inside itself and the two groups AND.
     * Hoisted here (and saveable) so switching tabs or rotating keeps it, but
     * a cold start goes back to "nothing selected".  The saved values are
     * primitives on purpose - a Set is not bundle saveable: bits 0/1 are
     * 列车接近预警 / 车次号校核, selTypesRaw is a '\u0000'-joined 车次类别 list. */
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    var selKindsRaw by rememberSaveable { mutableIntStateOf(0) }
    var selTypesRaw by rememberSaveable { mutableStateOf("") }
    val selKinds = remember(selKindsRaw) {
        setOfNotNull(
            if (selKindsRaw and 1 != 0) 0 else null,
            if (selKindsRaw and 2 != 0) 1 else null
        )
    }
    val selTypes = remember(selTypesRaw) {
        if (selTypesRaw.isEmpty()) emptySet()
        else selTypesRaw.split('\u0000').filter { it.isNotEmpty() }.toSet()
    }
    /* The pool the list draws from (the settings "only raw records" switch
     * already applied).  The sheet renders chip counts from it live, using
     * its own draft ticks, so a tick updates the other group's numbers. */
    val filterPool = remember(records, version, showRawOnly) {
        if (showRawOnly) records else records.filter { !it.isRawOnly }
    }
    val clearRecordFilter: () -> Unit = {
        selKindsRaw = 0
        selTypesRaw = ""
    }
    /* Hoisted out of RailListSub: switching tabs disposes the list, and a
     * local counter made the last card flash again on every return. */
    var flashedSeq by remember { mutableIntStateOf(0) }
    /* Also hoisted: the list must come back to the same scroll position when
     * the user returns from the map/settings tab, not jump to the newest card. */
    val listState = rememberLazyListState()
    /* Highest card seq already seen at the top of the list.  While the user
     * reads history, newer cards are counted by the floating "x个新卡片" chip. */
    var readSeq by remember {
        mutableIntStateOf(records.maxOfOrNull { it.seq } ?: 0)
    }
    val trainStatus by trainRepo.status.collectAsState()
    val trainDataVersion = trainStatus.updatedAt
    val identityRev by trainRepo.identityRev.collectAsState()
    val expandedCards = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()
    /* Map date: default today; switching tabs keeps the chosen day. */
    var mapDayEpoch by rememberSaveable {
        mutableStateOf(LocalDate.now().toEpochDay())
    }

    /* System notifications: the repository emits cards that just became fully
     * decoded; the notifier decides "new train only" vs "every report". */
    val appContext = LocalContext.current.applicationContext
    val notifier = remember { RailNotifier(appContext) }
    LaunchedEffect(notifyEnabled, notifyNewOnly, notifyKeywordOnly, notifyKeywords) {
        if (!notifyEnabled) return@LaunchedEffect
        repo.completeEvents.collect {
            notifier.onRecord(it, notifyNewOnly, notifyKeywordOnly, notifyKeywords)
        }
    }

    LaunchedEffect(tab) {
        /* 老版本的保存状态可能还留着 tab=2 (设置)，现在只有两个主标签。 */
        if (tab > 1) {
            tab = 0
            return@LaunchedEffect
        }
        if (tab == 1 && !locationAsked) {
            locationAsked = true
            onRequestLocation()
        }
    }

    if (showBleDialog) {
        AlertDialog(
            onDismissRequest = onDismissBle,
            title = { Text("选择蓝牙电台") },
            text = {
                if (bleDevices.isEmpty()) {
                    Text("扫描中…")
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(bleDevices) { (name, dev) ->
                            TextButton(onClick = { onConnectBle(dev) }) {
                                Text(name, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissBle) { Text("取消") }
            }
        )
    }

    if (showUsbDialog) {
        AlertDialog(
            onDismissRequest = onDismissUsb,
            title = { Text("选择 USB 设备") },
            text = {
                if (usbDevices.isEmpty()) {
                    Text(
                        "未检测到 USB 设备。\n" +
                        "· Type-C 直连：用数据线连接电台，并打开手机 OTG；\n" +
                        "· K 头写频线：CH340 / CP210x / FTDI / PL2303，38400 8N1。"
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(usbDevices) { dev ->
                            TextButton(onClick = { onConnectUsb(dev) }) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(usbDeviceName(dev))
                                    Text(
                                        usbDeviceTag(dev),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissUsb) { Text("取消") }
            }
        )
    }

    val action = pendingAction
    if (action != null) {
        AlertDialog(
            onDismissRequest = onDismissAction,
            title = { Text("卡片操作") },
            text = {
                Text(
                    "${action.displayTrain} · " +
                        cardTimeFormat.format(Date(action.timeMs)) +
                        (if (action.favorite) "\n已收藏" else "")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onToggleFavorite(action)
                    onDismissAction()
                }) {
                    Text(if (action.favorite) "取消收藏" else "收藏")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        onDismissAction()
                        onDeleteRequest(action)
                    }) { Text("删除", color = Color(0xFFC62828)) }
                    TextButton(onClick = onDismissAction) { Text("取消") }
                }
            }
        )
    }

    val deleting = pendingDelete
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = onDeleteCancel,
            title = { Text("删除记录") },
            text = { Text("确定删除 ${deleting.displayTrain} 这条记录？") },
            confirmButton = {
                TextButton(onClick = onDeleteConfirm) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = onDeleteCancel) { Text("取消") }
            }
        )
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var screen by rememberSaveable { mutableStateOf("main") }
    /* K10 Pro is receive-only in this app for now: the writing tools keep the
     * K1/K5 address layouts and must not touch it. */
    val toolsEnabled = radioModel.isNotEmpty() && radioModel != "k10"
    /* 时刻经由信息 page stack: the list, then at most one card.  Hoisted here
     * so the top-bar arrow and the system back key pop one level at a time
     * instead of leaving the whole screen. */
    var lookupTrain by rememberSaveable { mutableStateOf("") }
    var lookupStationIdx by rememberSaveable { mutableIntStateOf(-1) }
    var lookupStationName by rememberSaveable { mutableStateOf("") }
    var lookupLineIdx by rememberSaveable { mutableIntStateOf(-1) }
    var lookupLineName by rememberSaveable { mutableStateOf("") }
    val lookupPageOpen = lookupTrain.isNotEmpty() ||
        lookupStationIdx >= 0 || lookupLineIdx >= 0
    val closeLookupPage: () -> Unit = {
        when {
            lookupTrain.isNotEmpty() -> lookupTrain = ""
            lookupStationIdx >= 0 -> {
                lookupStationIdx = -1
                lookupStationName = ""
            }
            else -> {
                lookupLineIdx = -1
                lookupLineName = ""
            }
        }
    }
    val goBack: () -> Unit = {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            screen == "lookup" && lookupPageOpen -> closeLookupPage()
            else -> screen = "main"
        }
    }
    val radioVersion = (linkState as? LinkState.Connected)?.version ?: ""
    /* The map is a native View painted above the Compose canvas, so blank it
     * while the end drawer is open instead of letting the tiles cover it. */
    val mapCovered = drawerState.isOpen && screen == "main" && tab == 1

    BackHandler(enabled = drawerState.isOpen || screen != "main") { goBack() }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            /* Only the ☰ button opens the drawer; the swipe gesture is off
             * so the map and the lists can be swiped without side effects. */
            gesturesEnabled = false,
            drawerContent = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    ModalDrawerSheet(
                        drawerContainerColor = Color.White,
                        modifier = Modifier.width(292.dp)
                    ) {
                        DrawerHeader(radioVersion)
                        DrawerItem(
                            label = "时刻经由信息",
                            icon = Icons.Filled.Search,
                            selected = screen == "lookup"
                        ) {
                            screen = "lookup"
                            scope.launch { drawerState.close() }
                        }
                        DrawerItem(
                            label = "成就(测试)",
                            icon = Icons.Filled.EmojiEvents,
                            selected = screen == "achievements"
                        ) {
                            screen = "achievements"
                            scope.launch { drawerState.close() }
                        }
                        DrawerItem(
                            label = "设置",
                            icon = Icons.Filled.Settings,
                            selected = screen == "settings"
                        ) {
                            screen = "settings"
                            scope.launch { drawerState.close() }
                        }
                        DrawerItem(
                            label = "固件工具（测试版）",
                            icon = Icons.Filled.Build,
                            selected = screen == "tools",
                            enabled = toolsEnabled
                        ) {
                            screen = "tools"
                            scope.launch { drawerState.close() }
                        }
                        DrawerItem(
                            label = "频率编辑器（测试版）",
                            icon = Icons.Filled.Train,
                            selected = screen == "channels",
                            enabled = toolsEnabled
                        ) {
                            screen = "channels"
                            scope.launch { drawerState.close() }
                        }
                        DrawerItem(
                            label = "电台设置（测试版）",
                            icon = Icons.Filled.Settings,
                            selected = screen == "radioset",
                            enabled = toolsEnabled
                        ) {
                            screen = "radioset"
                            scope.launch { drawerState.close() }
                        }
                        if (radioModel.isEmpty()) {
                            Text(
                                "先在“设置 → 机型”里选择机型，上面的三个工具才可用。",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                            )
                        } else if (radioModel == "k10") {
                            Text(
                                "K10 Pro 目前仅支持蓝牙接收记录，固件工具 / 频率编辑器 / 电台设置暂不可用。",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        Column(Modifier.background(Color.White)) {
                            TopAppBar(
                                title = {
                                    Text(
                                        when {
                                            screen == "lookup" && lookupTrain.isNotEmpty() ->
                                                trainRepo.identity(lookupTrain).label
                                            screen == "lookup" && lookupStationIdx >= 0 ->
                                                lookupStationName
                                            screen == "lookup" && lookupLineIdx >= 0 ->
                                                lookupLineName
                                            screen == "lookup" -> "时刻经由信息"
                                            screen == "achievements" -> "成就(测试)"
                                            screen == "settings" -> "设置"
                                            screen == "tools" -> "固件工具"
                                            screen == "channels" -> "频率编辑器"
                                            screen == "radioset" -> "电台设置"
                                            else -> "LBJ固件伴侣"
                                        },
                                        fontWeight = FontWeight.SemiBold
                                    )
                                },
                                navigationIcon = {
                                    if (screen != "main") {
                                        IconButton(onClick = goBack) {
                                            Icon(
                                                Icons.Filled.ArrowBack,
                                                contentDescription = "返回",
                                                tint = Color(0xFF1565C0)
                                            )
                                        }
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = Color.White,
                                    titleContentColor = Color(0xFF1565C0)
                                ),
                                actions = {
                                    LinkDot(linkState)
                                    /* The hamburger belongs to the two main
                                     * tabs only; sub screens go back with ←. */
                                    if (screen == "main") {
                                        IconButton(
                                            onClick = { scope.launch { drawerState.open() } }
                                        ) {
                                            Icon(
                                                Icons.Filled.Menu,
                                                contentDescription = "菜单",
                                                tint = Color(0xFF1565C0)
                                            )
                                        }
                                    }
                                }
                            )
                            if (screen == "main") {
                                TabRow(
                                    selectedTabIndex = tab,
                                    containerColor = Color.White,
                                    contentColor = MaterialTheme.colorScheme.primary
                                ) {
                                    /* The 记录 tab is also the filter entry: from another tab
                                     * it just switches, while tapping it again (already
                                     * selected) pops the arrow and opens the sheet. */
                                    Tab(
                                        selected = tab == 0,
                                        onClick = {
                                            if (tab == 0) filterOpen = true else tab = 0
                                        },
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("记录")
                                                if (tab == 0) {
                                                    Icon(
                                                        Icons.Filled.ArrowDropDown,
                                                        contentDescription = "筛选记录",
                                                        tint = if (selKinds.isEmpty() &&
                                                            selTypes.isEmpty()
                                                        ) Color(0xFF90A4AE)
                                                        else MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    )
                                    Tab(
                                        selected = tab == 1,
                                        onClick = { tab = 1 },
                                        text = { Text("地图") }
                                    )
                                }
                            }
                        }
                    }
                ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            when (screen) {
                "lookup" -> TrainLookupScreen(
                    trainRepo = trainRepo,
                    status = trainStatus,
                    onUpdate = { scope.launch { trainRepo.update() } },
                    trainNo = lookupTrain,
                    stationIdx = lookupStationIdx,
                    stationName = lookupStationName,
                    lineIdx = lookupLineIdx,
                    lineName = lookupLineName,
                    onOpenTrain = { lookupTrain = it },
                    onOpenStation = { idx, name ->
                        lookupLineIdx = -1
                        lookupLineName = ""
                        lookupStationIdx = idx
                        lookupStationName = name
                    },
                    onOpenLine = { idx, name ->
                        lookupStationIdx = -1
                        lookupStationName = ""
                        lookupLineIdx = idx
                        lookupLineName = name
                    }
                )
                "achievements" -> AchievementScreen(achievements)
                "tools", "channels", "radioset" -> {
                    if (radioModel == "k10") {
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "K10 Pro 目前仅支持蓝牙接收记录，暂不支持固件工具 / 频率编辑器 / 电台设置。",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    } else {
                        val toolTarget = ToolTarget(
                            device = toolDevice,
                            ble = if (toolBleReady) bleManager else null,
                            blockedReason = if (
                                linkState is LinkState.Connected &&
                                linkState.transport == Transport.BLE &&
                                !toolBleReady
                            ) {
                                "K10 Pro 内置蓝牙只能收记录，写操作请用 USB 或 K 头蓝牙适配器"
                            } else null,
                            model = radioModel,
                            onPrepare = onToolPrepare,
                            onFinished = onToolFinished
                        )
                        when (screen) {
                            "tools" -> FirmwareToolsScreen(toolTarget)
                            "channels" -> ChannelEditorScreen(toolTarget)
                            else -> RadioSettingsScreen(toolTarget)
                        }
                    }
                }
                "settings" -> SettingsSub(
                    linkState = linkState,
                    radioModel = radioModel,
                    onRadioModel = onRadioModel,
                    showRawOnly = showRawOnly,
                    railOverlay = railOverlay,
                    showDebug = showDebug,
                    mapLabelSizeSp = mapLabelSizeSp,
                    mapTextScale = mapTextScale,
                    notifyEnabled = notifyEnabled,
                    notifyNewOnly = notifyNewOnly,
                    notifyKeywordOnly = notifyKeywordOnly,
                    notifyKeywords = notifyKeywords,
                    notifyPermission = notifyPermission,
                    checkingUpdate = checkingUpdate,
                    onOpenBle = onOpenBle,
                    onOpenUsb = onOpenUsb,
                    onDisconnect = onDisconnect,
                    onToggleRawOnly = onToggleRawOnly,
                    onToggleRailOverlay = onToggleRailOverlay,
                    onToggleDebug = onToggleDebug,
                    onToggleNotify = onToggleNotify,
                    onToggleNotifyNewOnly = onToggleNotifyNewOnly,
                    onToggleNotifyKeywordOnly = onToggleNotifyKeywordOnly,
                    onAddNotifyKeyword = onAddNotifyKeyword,
                    onRemoveNotifyKeyword = onRemoveNotifyKeyword,
                    onTestNotify = { notifier.test() },
                    trainStatus = trainStatus,
                    onUpdateTrainData = { scope.launch { trainRepo.update() } },
                    achievements = achievements,
                    repo = repo,
                    onLabelSize = onLabelSize,
                    onTextScale = onTextScale,
                    onCheckUpdate = onCheckUpdate,
                    onFeedback = onFeedback,
                    onClear = onClear,
                    userName = userName,
                    userId = userId,
                    onSaveUserName = onSaveUserName,
                    onRegenerateId = onRegenerateId
                )
                else -> when (tab) {
                0 -> RailListSub(
                    records = records,
                    version = version,
                    showRawOnly = showRawOnly,
                    selKinds = selKinds,
                    selTypes = selTypes,
                    onClearFilter = clearRecordFilter,
                    lastAdded = lastAdded,
                    flashedSeq = flashedSeq,
                    onFlashed = { flashedSeq = it },
                    listState = listState,
                    readSeq = readSeq,
                    onMarkRead = { seq -> if (seq > readSeq) readSeq = seq },
                    userFix = userFix,
                    trainRepo = trainRepo,
                    trainDataVersion = trainDataVersion,
                    expandedCards = expandedCards,
                    debugOpen = showDebug,
                    debug = debug,
                    onClearLog = { RailDebug.clear() },
                    onJumpToMap = { rec ->
                        val lat = rec.latitude
                        val lon = rec.longitude
                        if (lat != null && lon != null) {
                            val cardDay = localDayEpoch(rec.timeMs)
                            val ident = trainRepo.identity(rec.displayTrain)
                            /* The marker for a train carries its newest fix on
                             * that day, so center there, not on an older card
                             * of the same train (or a newer card from another
                             * day).  Multi-number trains (V996/V997) are one
                             * map track, so match by canonical key. */
                            val newest = records
                                .filter {
                                    trainRepo.identity(it.displayTrain).key == ident.key &&
                                        it.latitude != null && it.longitude != null &&
                                        !it.isRawOnly && it.displayTrain != "--" &&
                                        localDayEpoch(it.timeMs) == cardDay
                                }
                                .maxByOrNull { it.timeMs }
                            MapCameraState.selectedTrain = ident.label
                            mapDayEpoch = cardDay
                            centerSeq += 1
                            mapCenter = MapCenter(
                                newest?.latitude ?: lat,
                                newest?.longitude ?: lon,
                                centerSeq
                            )
                            tab = 1
                        }
                    },
                    onCardLongPress = onCardLongPress
                )
                1 -> RailMapSub(
                    covered = mapCovered,
                    records = records,
                    version = version,
                    trainRepo = trainRepo,
                    identityRev = identityRev,
                    selectedDayEpoch = mapDayEpoch,
                    onDayChange = { mapDayEpoch = it },
                    centerRequest = mapCenter,
                    userFix = userFix,
                    railOverlay = railOverlay,
                    labelSizeSp = mapLabelSizeSp,
                    textScale = mapTextScale,
                    onRequestLocation = onRequestLocation
                )
            }
            }
        }
                }
            }
        }
    }

    if (filterOpen) {
        RecordFilterSheet(
            pool = filterPool,
            initialKinds = selKinds,
            initialTypes = selTypes,
            onClear = {
                clearRecordFilter()
                filterOpen = false
            },
            onApply = { kinds, types ->
                selKindsRaw = (if (0 in kinds) 1 else 0) or (if (1 in kinds) 2 else 0)
                selTypesRaw = types.joinToString("\u0000")
                filterOpen = false
            },
            onDismiss = { filterOpen = false }
        )
    }
}

@Composable
private fun DrawerHeader(radioVersion: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 30.dp, bottom = 14.dp)
    ) {
        Text(
            "LBJ固件伴侣",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF1565C0)
        )
        Text(
            "版本 ${BuildConfig.VERSION_NAME}",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.outline
        )
        if (radioVersion.isNotEmpty()) {
            Text(
                "电台 $radioVersion",
                fontSize = 11.sp,
                color = Color(0xFF2E7D32),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun DrawerItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    NavigationDrawerItem(
        label = {
            Text(
                label,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (enabled) Color(0xFF37474F) else Color(0xFFB0BEC5)
            )
        },
        icon = {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) Color(0xFF78909C) else Color(0xFFCFD8DC)
            )
        },
        selected = selected,
        onClick = { if (enabled) onClick() },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = Color(0xFFE3F2FD),
            selectedTextColor = Color(0xFF1565C0),
            selectedIconColor = Color(0xFF1565C0),
            unselectedTextColor = Color(0xFF37474F),
            unselectedIconColor = Color(0xFF78909C)
        )
    )
}

@Composable
private fun RadioModelChoice(label: String, sub: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun LinkDot(state: LinkState) {
    val color = when (state) {
        is LinkState.Connected -> Color(0xFF2E7D32)
        is LinkState.Connecting -> Color(0xFFFB8C00)
        is LinkState.Error -> Color(0xFFC62828)
        else -> Color(0xFFB0BEC5)
    }
    Box(
        Modifier
            .padding(end = 16.dp)
            .size(12.dp)
            .clip(CircleShape)
            .background(color)
    )
}

/** 车次类型 the list could not derive (military blocks, half-merged pages). */
private const val RECORD_TYPE_OTHER = "未分类"

/** Filter category of a record: its 车次类型, or 未分类 when it has none. */
private val RailRecord.filterType: String
    get() = trainType.ifEmpty { RECORD_TYPE_OTHER }

/** 条件1 items.  The index is what gets saved, so keep the order stable. */
private val RECORD_KIND_LABELS = listOf("列车接近预警", "车次号校核")

/** 0 = 列车接近预警 (LBJ), 1 = 车次号校核 (TDCS). */
private fun recordKindIndex(r: RailRecord): Int =
    if (r.kind == RailRecord.Kind.LBJ) 0 else 1

/**
 * Bottom sheet behind the 记录 tab's arrow.  条件1 is the record kind
 * (列车接近预警 / 车次号校核), 条件2 the 车次类别.  Nothing ticked means "no
 * condition" - the whole list; ticking narrows it, each group is an OR inside
 * itself and the two groups AND.  Chip counts are faceted: one group's numbers
 * follow the draft ticks of the other group, so they always say what that chip
 * would show.  Chips with no records are hidden, unless they are ticked (a
 * ticked one must stay visible to stay untickable by hand).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RecordFilterSheet(
    pool: List<RailRecord>,
    initialKinds: Set<Int>,
    initialTypes: Set<String>,
    onClear: () -> Unit,
    onApply: (Set<Int>, Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftKinds by remember { mutableStateOf(initialKinds) }
    var draftTypes by remember { mutableStateOf(initialTypes) }

    /* 记录类型 ignores its own ticks but follows the 类别 ticks; the 类别
     * counts do the opposite. */
    val kindRows = remember(pool, draftTypes) {
        RECORD_KIND_LABELS.mapIndexed { idx, label ->
            Triple(
                idx,
                label,
                pool.count {
                    recordKindIndex(it) == idx &&
                        (draftTypes.isEmpty() || it.filterType in draftTypes)
                }
            )
        }
    }
    val typeRows = remember(pool, draftKinds, draftTypes) {
        val rows = pool
            .filter { draftKinds.isEmpty() || recordKindIndex(it) in draftKinds }
            .groupingBy { it.filterType }
            .eachCount()
            .toList()
            .filter { (label, count) -> count > 0 || label in draftTypes }
            .sortedWith(
                compareBy<Pair<String, Int>>(
                    { it.first == RECORD_TYPE_OTHER },
                    { -it.second },
                    { it.first }
                )
            )
            .toMutableList()
        /* A ticked 类别 whose kind selection left it empty keeps a (0) row;
         * otherwise the only way to drop it would be 清除筛选. */
        for (t in draftTypes) if (rows.none { it.first == t }) rows.add(t to 0)
        rows
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            Text("筛选记录", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "不选为全部，选中只看这些；同组多选为“或”，两组之间同时满足。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                "记录类型",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF37474F),
                modifier = Modifier.padding(top = 14.dp, bottom = 2.dp)
            )
            if (kindRows.none { it.third > 0 || it.first in draftKinds }) {
                Text(
                    "当前没有记录",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    kindRows.forEach { (idx, label, count) ->
                        val selected = idx in draftKinds
                        if (count == 0 && !selected) return@forEach
                        FilterChip(
                            selected = selected,
                            onClick = {
                                draftKinds =
                                    if (selected) draftKinds - idx else draftKinds + idx
                            },
                            label = { Text("$label ($count)", fontSize = 12.sp) }
                        )
                    }
                }
            }
            Text(
                "车次类别",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF37474F),
                modifier = Modifier.padding(top = 14.dp, bottom = 2.dp)
            )
            if (typeRows.isEmpty()) {
                Text(
                    "当前没有记录",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        typeRows.forEach { (label, count) ->
                            val selected = label in draftTypes
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    draftTypes =
                                        if (selected) draftTypes - label
                                        else draftTypes + label
                                },
                                label = { Text("$label ($count)", fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onClear) { Text("清除筛选") }
                Spacer(Modifier.weight(1f))
                Button(onClick = { onApply(draftKinds, draftTypes) }) { Text("确认") }
            }
        }
    }
}

@Composable
private fun RailListSub(
    records: List<RailRecord>,
    version: Int,
    showRawOnly: Boolean,
    selKinds: Set<Int>,
    selTypes: Set<String>,
    onClearFilter: () -> Unit,
    lastAdded: Int,
    flashedSeq: Int,
    onFlashed: (Int) -> Unit,
    listState: LazyListState,
    readSeq: Int,
    onMarkRead: (Int) -> Unit,
    userFix: LocationTracker.Fix?,
    trainRepo: TrainRepository,
    trainDataVersion: Long,
    expandedCards: MutableMap<String, Boolean>,
    debugOpen: Boolean,
    debug: RailDebug.Snapshot,
    onClearLog: () -> Unit,
    onJumpToMap: (RailRecord) -> Unit,
    onCardLongPress: (RailRecord) -> Unit
) {
    var logOpen by remember(debugOpen) { mutableStateOf(debugOpen) }
    /* version is a key too: a merge replaces the record instance, but keying
     * on it makes the list recompute even if some future path mutates in
     * place again. */
    /* userFix.timeMs is a key so a fix that arrives after the cards were
     * built recomposes the list and the per-card distance appears. */
    val base = remember(records, version, showRawOnly, userFix?.timeMs) {
        if (showRawOnly) records else records.filter { !it.isRawOnly }
    }
    /* Include semantics: an empty group imposes no condition, so the default
     * list is everything; the two groups AND together. */
    val visible = remember(base, selKinds, selTypes) {
        if (selKinds.isEmpty() && selTypes.isEmpty()) base
        else base.filter { r ->
            (selKinds.isEmpty() || recordKindIndex(r) in selKinds) &&
                (selTypes.isEmpty() || r.filterType in selTypes)
        }
    }
    /* "At top" drives the floating back-to-top chip and clears the unseen-new
     * counter whenever the user reaches the first card (tap or manual scroll). */
    val isAtTop by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset == 0
        }
    }
    val maxSeq = records.maxOfOrNull { it.seq } ?: 0
    LaunchedEffect(isAtTop, maxSeq) {
        if (isAtTop) onMarkRead(maxSeq)
    }
    val scope = rememberCoroutineScope()
    /* Two flashes on the card that just appeared.  A page that merges into an
     * existing card does not change lastAdded, so the list stays put.  The
     * effect keys on lastAdded only: keying it on `records` too would cancel
     * the animation every time a merge lands and leave the card highlighted. */
    val latestVisible = rememberUpdatedState(visible)
    var flashing by remember { mutableStateOf(0) }
    var flashOn by remember { mutableStateOf(false) }
    LaunchedEffect(lastAdded) {
        if (lastAdded <= 0 || lastAdded == flashedSeq) return@LaunchedEffect
        /* The repository emits the card and the counter on two flows; wait
         * briefly for the list to contain it instead of giving up. */
        var idx = -1
        for (i in 0 until 10) {
            idx = latestVisible.value.indexOfFirst { it.seq == lastAdded }
            if (idx >= 0) break
            delay(60)
        }
        if (idx < 0) return@LaunchedEffect
        onFlashed(lastAdded)
        /* Reading history: never yank the list back to the newest card.  Only
         * keep the new card in view when the user was already at the top; a
         * keyed LazyColumn anchors the old first card, leaving index 1/offset 0
         * after an insert at the head. */
        val atTopNow = listState.firstVisibleItemIndex == 0 &&
            listState.firstVisibleItemScrollOffset == 0
        val wasAtTop = listState.firstVisibleItemIndex == 1 &&
            listState.firstVisibleItemScrollOffset == 0 &&
            latestVisible.value.firstOrNull()?.seq == lastAdded
        if (atTopNow || wasAtTop) {
            listState.scrollToItem(0)
        }
        flashing = lastAdded
        repeat(2) {
            flashOn = true
            delay(220)
            flashOn = false
            delay(180)
        }
    }
    Column(Modifier.fillMaxSize()) {
        /* A quiet strip so a filtered list never looks like lost records. */
        if (visible.size != base.size) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFEFF4FA))
                    .clickable(onClick = onClearFilter)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "筛选：显示 ${visible.size} / ${base.size} 条",
                    fontSize = 11.sp,
                    color = Color(0xFF37474F)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "清除筛选",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (visible.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Filled.Train,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            base.isNotEmpty() ->
                                "没有符合筛选条件的记录\n点“记录”标签的 ▾ 可调整筛选"
                            records.isEmpty() ->
                                "暂无列车接近预警/车次号校核记录\n连接蓝牙或 USB 后实时出现"
                            else -> "仅原始码记录已隐藏\n可在设置中打开"
                        },
                        color = MaterialTheme.colorScheme.outline,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (base.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = onClearFilter) { Text("清除筛选") }
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(vertical = 6.dp)
                ) {
                    items(visible, key = { it.id }) { r ->
                        RailCard(
                            r, onJumpToMap, onCardLongPress, userFix,
                            flash = flashOn && r.seq == flashing,
                            trainRepo = trainRepo,
                            trainDataVersion = trainDataVersion,
                            expanded = expandedCards[r.id] == true,
                            onToggleExpand = {
                                expandedCards[r.id] = !(expandedCards[r.id] ?: false)
                            }
                        )
                    }
                }
                if (!isAtTop) {
                    val newCount = visible.count { it.seq > readSeq }
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .clickable {
                                scope.launch { listState.animateScrollToItem(0) }
                            },
                        shape = RoundedCornerShape(50),
                        color = Color.White,
                        shadowElevation = 4.dp,
                        border = BorderStroke(1.dp, Color(0xFFD6E2F0))
                    ) {
                        Text(
                            if (newCount > 0) "${newCount}个新卡片" else "回到顶部",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(
                                horizontal = 14.dp, vertical = 6.dp
                            )
                        )
                    }
                }
            }
        }
        if (debugOpen) {
            DebugPanel(
                debug = debug,
                open = logOpen,
                onToggle = { logOpen = !logOpen },
                onClear = onClearLog
            )
        }
    }
}

/**
 * Receive log under the record list.  One line per body and per record, written
 * before the app's merge/hide gates, so "the phone never saw the page" and
 * "the phone saw it and merged it wrongly" look different.
 */
@Composable
private fun DebugPanel(
    debug: RailDebug.Snapshot,
    open: Boolean,
    onToggle: () -> Unit,
    onClear: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val lastBody = if (debug.lastBodyMs == 0L) "--"
        else clock.format(Date(debug.lastBodyMs))

    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFF2F5F9))
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (open) "▾ 调试日志" else "▸ 调试日志",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF37474F)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "收 ${debug.bodies}(推${debug.pushes}/轮${debug.polls}) · 丢 ${debug.drops} · 最后 $lastBody",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = if (debug.drops > 0) Color(0xFFC62828)
                else Color(0xFF546E7A)
            )
            Spacer(Modifier.weight(1f))
            if (open) {
                TextButton(
                    onClick = { clipboard.setText(AnnotatedString(RailDebug.dump())) },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("复制", fontSize = 12.sp) }
                TextButton(
                    onClick = onClear,
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) { Text("清空", fontSize = 12.sp) }
            }
        }
        if (open) {
            val state = rememberLazyListState()
            LaunchedEffect(debug.lines.size) {
                if (debug.lines.isNotEmpty()) {
                    state.scrollToItem(debug.lines.lastIndex)
                }
            }
            if (debug.lines.isEmpty()) {
                Text(
                    "暂无数据。连接后这里会出现每一帧 0x0741/0x0744 和每条记录的判定结果。",
                    fontSize = 11.sp,
                    color = Color(0xFF78909C),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .padding(horizontal = 8.dp)
                ) {
                    items(debug.lines) { line ->
                        Text(
                            line,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when {
                                line.contains(" SYS ") -> Color(0xFFC62828)
                                line.contains(" ING ") -> Color(0xFF1B5E20)
                                else -> Color(0xFF37474F)
                            }
                        )
                    }
                }
            }
            Text(
                "地址统计：" + debug.addrs.joinToString("  ") { "${it.first}×${it.second}" },
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF78909C),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailCard(
    rec: RailRecord,
    onJumpToMap: (RailRecord) -> Unit,
    onCardLongPress: (RailRecord) -> Unit,
    userFix: LocationTracker.Fix? = null,
    flash: Boolean = false,
    trainRepo: TrainRepository,
    trainDataVersion: Long,
    expanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val trainInfo by produceState<TrainInfo?>(
        initialValue = null,
        key1 = "${rec.id}|${rec.displayTrain}|$trainDataVersion"
    ) {
        value = withContext(Dispatchers.IO) { trainRepo.lookup(rec) }
    }
    val isLbj = rec.kind == RailRecord.Kind.LBJ
    val located = isLbj && rec.latitude != null && rec.longitude != null
    /* Straight-line distance to the phone fix, shown above the raw block.  The
     * fix is WGS-84 and so is the record, so no GCJ conversion here. */
    val distanceKm = if (located && userFix != null) {
        distanceKmBetween(userFix.lat, userFix.lon, rec.latitude!!, rec.longitude!!)
    } else null
    val border by animateColorAsState(
        if (flash) Color(0xFFFB8C00) else Color(0xFFE3EAF3),
        label = "cardBorder"
    )
    val fill by animateColorAsState(
        if (flash) Color(0xFFFFF3E0) else Color.White,
        label = "cardFill"
    )
    Card(
        modifier = Modifier
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (located) onJumpToMap(rec) },
                onLongClick = { onCardLongPress(rec) }
            ),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = fill),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(if (flash) 2.dp else 1.dp, border)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isLbj) Icons.Filled.Train else Icons.Filled.GraphicEq,
                    contentDescription = null,
                    tint = if (isLbj) Color(0xFF1565C0) else Color(0xFF6A1B9A),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (isLbj) "列车接近预警" else "车次号校核",
                    color = if (isLbj) Color(0xFF1565C0) else Color(0xFF6A1B9A),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (rec.seq > 0) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "#${rec.seq}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF90A4AE)
                    )
                }
                if (rec.favorite) {
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = "已收藏",
                        tint = Color(0xFFF9A825),
                        modifier = Modifier.size(15.dp)
                    )
                }
                if (rec.isRawOnly) {
                    Badge("仅原始")
                } else if (rec.quality == 1) {
                    Badge("低质量")
                }
                Spacer(Modifier.weight(1f))
                Text(
                    cardTimeFormat.format(Date(rec.timeMs)),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.outline
                )
                if (rec.rssi > -128) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "${rec.rssi}dBm",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rec.displayTrain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
                if (isLbj && rec.direction != "--") {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        rec.direction,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (rec.trainType.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        rec.trainType,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (rec.speed != "-") {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${rec.speed} km/h",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (located) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = Color(0xFF2E7D32),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            val fields = railFields(rec)
            val mid = (fields.size + 1) / 2
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    fields.take(mid).forEach { FieldRow(it) }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    fields.drop(mid).forEach { FieldRow(it) }
                }
            }
            if (distanceKm != null) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = Color(0xFF1565C0),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        String.format(Locale.US, "距离 %.1f km", distanceKm),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF1565C0)
                    )
                }
            }
            if (rec.rawEntries.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "原始",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                var lastTime = -1L
                rec.rawEntries.forEach { entry ->
                    val stamp = if (entry.timeMs == lastTime) "        "
                        else timeFormat.format(Date(entry.timeMs))
                    lastTime = entry.timeMs
                    Text(
                        "$stamp  ${entry.text}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline,
                        lineHeight = 14.sp
                    )
                }
            }
            val info = trainInfo
            if (info != null) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color(0xFFE3EAF3))
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpand() }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess
                        else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = Color(0xFF1565C0),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (expanded) "收起时刻/经由" else "展开时刻/经由",
                        fontSize = 12.sp,
                        color = Color(0xFF1565C0)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${info.from} → ${info.to}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                if (expanded) {
                    TrainDetailSection(info, currentStopIndex(info, rec))
                }
            }
        }
    }
}

@Composable
internal fun TrainDetailSection(info: TrainInfo, here: Int) {
    val pair = info.pair
    val hasCode = pair != null && pair.chg.isNotEmpty() && pair.codes.isNotEmpty()
    /* Same per-stop code rule as the web: a change station shows old/new and
     * switches the current code; every other station shows the current code. */
    val codeText = remember(info) {
        if (!hasCode) emptyList()
        else {
            val p = pair!!
            val out = arrayOfNulls<String>(info.stops.size)
            var cur = p.start.coerceIn(0, p.codes.lastIndex)
            val chgAt = p.chg.toMap()
            for (i in info.stops.indices) {
                val nxt = chgAt[i]
                if (nxt != null) {
                    val n = if (nxt in p.codes.indices) nxt else cur
                    out[i] = "${p.codes[cur]}/${p.codes[n]}"
                    cur = n
                } else {
                    out[i] = p.codes[cur]
                }
            }
            out.toList()
        }
    }
    val revSet = remember(info) { pair?.rev ?: emptySet() }
    val title = pair?.label?.takeIf { it.isNotEmpty() } ?: info.no
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Text(
            "$title · ${info.from} → ${info.to}",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "全程 ${info.totalKm} km · ${info.stops.size} 站" +
                (if (info.variants > 1) " · ${info.variants} 个运行区段" else ""),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.outline
        )
        val meta = listOfNotNull(
            info.model.takeIf { it.isNotEmpty() }?.let { "车型 $it" },
            info.bureau.takeIf { it.isNotEmpty() }?.let { "担当 $it" },
            info.eat.takeIf { it.isNotEmpty() }?.let { "餐车 $it" },
            info.aliasOf.takeIf { it.isNotEmpty() && pair == null }?.let { "同 $it" }
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(
                meta,
                fontSize = 11.sp,
                color = Color(0xFF1565C0),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (info.desc.isNotEmpty()) {
            Text(
                info.desc,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
        if (hasCode) {
            Text(
                "车次列在变号站显示 旧号/新号，调 为调向站。",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        val stationWeight = if (hasCode) 1.1f else 1.25f
        val lineWeight = if (hasCode) 0.9f else 1f
        val timeWidth = if (hasCode) 80.dp else 88.dp
        val kmWidth = if (hasCode) 40.dp else 44.dp
        val codeWidth = 64.dp
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "#", Modifier.width(22.dp), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Text(
                "站", Modifier.weight(stationWeight), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
            if (hasCode) {
                Text(
                    "车次", Modifier.width(codeWidth), fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Text(
                "到 / 发", Modifier.width(timeWidth), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Text(
                "km", Modifier.width(kmWidth), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Text(
                "线路", Modifier.weight(lineWeight), fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color(0xFFE3EAF3))
        )
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .verticalScroll(rememberScrollState())
        ) {
            info.stops.forEachIndexed { i, s ->
                val highlight = i == here
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (highlight) Color(0xFFFFF3E0) else Color.Transparent
                        )
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${i + 1}",
                        Modifier.width(22.dp),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Row(
                        Modifier.weight(stationWeight),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            s.name,
                            Modifier.weight(1f, fill = false),
                            fontSize = 11.sp,
                            fontWeight = if (highlight) FontWeight.SemiBold
                            else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (i in revSet) {
                            Spacer(Modifier.width(3.dp))
                            Text(
                                "调",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFEA580C),
                                modifier = Modifier
                                    .background(Color(0xFFFFF7ED), RoundedCornerShape(3.dp))
                                    .border(1.dp, Color(0xFFFED7AA), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 3.dp)
                            )
                        }
                    }
                    if (hasCode) {
                        Text(
                            codeText.getOrNull(i) ?: "",
                            Modifier.width(codeWidth),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        "${fmtTrainMin(s.arr)} / ${fmtTrainMin(s.dep)}",
                        Modifier.width(timeWidth),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${s.km}",
                        Modifier.width(kmWidth),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        s.line.substringBefore('/').ifEmpty { "—" },
                        Modifier.weight(lineWeight),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

internal fun fmtTrainMin(v: Int?): String {
    if (v == null) return "—"
    val day = v / 1440
    val hh = (v % 1440) / 60
    val mm = v % 60
    return String.format(Locale.US, "%02d:%02d", hh, mm) +
        (if (day > 0) "+$day" else "")
}

private fun currentStopIndex(info: TrainInfo, rec: RailRecord): Int {
    val km = when (rec.kind) {
        RailRecord.Kind.LBJ -> rec.shownKm.toDoubleOrNull()
        RailRecord.Kind.TDCS -> parseKmPost(rec.kmPost)
    } ?: return -1
    var best = -1
    var bestDist = Double.MAX_VALUE
    info.stops.forEachIndexed { i, s ->
        val d = kotlin.math.abs(s.km - km)
        if (d < bestDist) {
            bestDist = d
            best = i
        }
    }
    return if (bestDist <= 50.0) best else -1
}

private fun parseKmPost(s: String): Double? {
    val m = Regex("K(\\d+)\\+(\\d+)").find(s) ?: return null
    val km = m.groupValues[1].toDoubleOrNull() ?: return null
    val meter = m.groupValues[2].toDoubleOrNull() ?: 0.0
    return km + meter / 1000.0
}

private fun localDayEpoch(timeMs: Long): Long =
    Instant.ofEpochMilli(timeMs).atZone(ZoneId.systemDefault())
        .toLocalDate().toEpochDay()

@Composable
private fun Badge(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color(0xFFFB8C00),
        modifier = Modifier.padding(start = 6.dp)
    )
}

@Composable
private fun FieldRow(field: RailField) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            field.key,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.weight(1f))
        Text(
            if (field.value.isEmpty()) "--" else field.value,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Port of iOS RailTabView.railFields(_:) — the two-column field grid. */
private fun railFields(rec: RailRecord): List<RailField> {
    if (rec.kind == RailRecord.Kind.TDCS) {
        return listOf(
            RailField("信号", rec.sig),
            RailField("信号类型", rec.sigType),
            RailField("本务/补机", rec.crew),
            RailField("车次种类", rec.trainClass.ifEmpty { "--" }),
            RailField("车次", rec.paddedTrainNumber),
            RailField("车型", rec.locoType),
            RailField("机车号", if (rec.locoNo > 0) rec.locoNo.toString() else "--"),
            RailField("公里标", rec.kmPost),
            RailField("总重", if (rec.weight > 0) "${rec.weight}t" else "--"),
            RailField("计长", if (rec.length10 > 0) {
                String.format(Locale.US, "%.1f", rec.length10 / 10.0)
            } else "--"),
            RailField("辆数", if (rec.cars > 0) rec.cars.toString() else "--"),
            RailField("车站", "${rec.station}${if (rec.stationExt > 0) "/${rec.stationExt}" else ""}"),
            RailField("区间", rec.section.toString()),
            RailField("线路", rec.routeCode.toString()),
            RailField("司机", if (rec.driver == "0") "--" else rec.driver),
            RailField("状态", if (rec.testFrame) "TEST/CRC ok" else "ok/CRC ok")
        )
    }
    return listOf(
        RailField("方向", rec.direction),
        RailField("前缀", rec.trainPrefix.ifEmpty { "--" }),
        RailField("车型", rec.model),
        RailField("车号", rec.registration.ifEmpty { "--" }),
        RailField("线路", rec.routeName.ifEmpty { "--" }),
        RailField("公里标", rec.km),
        RailField("报文", if (rec.hasDetail && rec.hasShort) "短报文+详情"
        else if (rec.hasDetail) "详情" else if (rec.hasShort) "短报文" else "--")
    )
}

@Composable
private fun RailMapSub(
    records: List<RailRecord>,
    version: Int,
    trainRepo: TrainRepository,
    identityRev: Long,
    selectedDayEpoch: Long,
    onDayChange: (Long) -> Unit,
    centerRequest: MapCenter?,
    userFix: LocationTracker.Fix?,
    railOverlay: Boolean,
    labelSizeSp: Float,
    textScale: Float,
    onRequestLocation: () -> Unit,
    covered: Boolean = false
) {
    var mapView by remember { mutableStateOf<RailMapView?>(null) }
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val selectedDay = remember(selectedDayEpoch) {
        LocalDate.ofEpochDay(selectedDayEpoch)
    }
    val dayStart = remember(selectedDayEpoch) {
        selectedDay.atStartOfDay(zone).toInstant().toEpochMilli()
    }
    val dayEnd = remember(selectedDayEpoch) {
        selectedDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }
    val dayText = remember(selectedDayEpoch) {
        DateTimeFormatter.ofPattern("yyyy/MM/dd").format(selectedDay)
    }
    val todayEpoch = LocalDate.now().toEpochDay()
    var dayRecenterSeq by remember { mutableIntStateOf(0) }
    val tracks = remember(records, version, dayStart, dayEnd, identityRev) {
        records.filter {
            it.timeMs in dayStart until dayEnd &&
                it.kind == RailRecord.Kind.LBJ &&
                it.latitude != null && it.longitude != null &&
                /* A detail page without its own short half has no train number
                 * (the borrow from the session is display-only).  Plot only
                 * records with a real number; raw-only cards never get a dot. */
                !it.isRawOnly && it.displayTrain != "--"
        }.groupBy { trainRepo.identity(it.displayTrain).key }.map { (key, list) ->
            RailMapView.TrainTrack(
                trainRepo.identity(key).label,
                list.sortedBy { it.timeMs }.map {
                    RailMapView.Fix(it.latitude!!, it.longitude!!, it.timeMs)
                }
            )
        }
    }
    LaunchedEffect(dayRecenterSeq, mapView) {
        if (dayRecenterSeq == 0) return@LaunchedEffect
        val newest = tracks.flatMap { it.fixes }.maxByOrNull { it.timeMs }
            ?: return@LaunchedEffect
        mapView?.setCenter(newest.lat, newest.lon)
    }
    Column(Modifier.fillMaxSize().clipToBounds()) {
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            AndroidView(
                factory = { ctx ->
                    RailMapView(ctx).also {
                        mapView = it
                        it.setLabelSize(labelSizeSp)
                        it.setBaseScale(textScale)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (covered) 0f else 1f)
            ) { view ->
                view.setTracks(tracks)
                view.setRailOverlay(railOverlay)
                view.setLabelSize(labelSizeSp)
                view.setBaseScale(textScale)
                if (userFix != null) {
                    view.setUserLocation(userFix.lat, userFix.lon, userFix.accuracy)
                }
                if (centerRequest != null && view.appliedCenterSeq != centerRequest.seq) {
                    view.setCenter(centerRequest.lat, centerRequest.lon)
                    view.appliedCenterSeq = centerRequest.seq
                    MapCameraState.appliedCenterSeq = centerRequest.seq
                }
            }
            Column(
                Modifier.align(Alignment.TopEnd).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SmallFloatingActionButton(
                    onClick = { mapView?.zoomIn() },
                    containerColor = Color.White,
                    contentColor = Color(0xFF1565C0)
                ) { Icon(Icons.Filled.Add, contentDescription = "放大") }
                SmallFloatingActionButton(
                    onClick = { mapView?.zoomOut() },
                    containerColor = Color.White,
                    contentColor = Color(0xFF1565C0)
                ) { Icon(Icons.Filled.Remove, contentDescription = "缩小") }
            }
            FloatingActionButton(
                onClick = {
                    onRequestLocation()
                    if (mapView?.recenterOnUser() != true) {
                        Toast.makeText(context, "正在获取定位…", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                containerColor = Color(0xFF1565C0),
                contentColor = Color.White
            ) { Icon(Icons.Filled.MyLocation, contentDescription = "定位") }
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 40.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                shadowElevation = 3.dp
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            onDayChange(selectedDayEpoch - 1)
                            dayRecenterSeq++
                        },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowLeft,
                            contentDescription = "前一天"
                        )
                    }
                    Text(
                        dayText,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = {
                            onDayChange(selectedDayEpoch + 1)
                            dayRecenterSeq++
                        },
                        enabled = selectedDayEpoch < todayEpoch,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowRight,
                            contentDescription = "后一天"
                        )
                    }
                }
            }
            if (tracks.isEmpty()) {
                Text(
                    "$dayText 当天暂无列车定位",
                    color = MaterialTheme.colorScheme.outline,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsSub(
    linkState: LinkState,
    showRawOnly: Boolean,
    railOverlay: Boolean,
    showDebug: Boolean,
    mapLabelSizeSp: Float,
    mapTextScale: Float,
    notifyEnabled: Boolean,
    notifyNewOnly: Boolean,
    notifyKeywordOnly: Boolean,
    notifyKeywords: List<NotifyKeyword>,
    notifyPermission: Boolean,
    radioModel: String,
    checkingUpdate: Boolean,
    onOpenBle: () -> Unit,
    onOpenUsb: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleRawOnly: (Boolean) -> Unit,
    onToggleRailOverlay: (Boolean) -> Unit,
    onToggleDebug: (Boolean) -> Unit,
    onToggleNotify: (Boolean) -> Unit,
    onToggleNotifyNewOnly: (Boolean) -> Unit,
    onToggleNotifyKeywordOnly: (Boolean) -> Unit,
    onAddNotifyKeyword: (KeywordField, String) -> Boolean,
    onRemoveNotifyKeyword: (NotifyKeyword) -> Unit,
    onRadioModel: (String) -> Unit,
    onTestNotify: () -> Unit,
    trainStatus: TrainDataStatus,
    onUpdateTrainData: () -> Unit,
    achievements: AchievementEngine,
    repo: RailRepository,
    onLabelSize: (Float) -> Unit,
    onTextScale: (Float) -> Unit,
    onCheckUpdate: () -> Unit,
    onFeedback: () -> Unit,
    onClear: () -> Unit,
    userName: String,
    userId: String,
    onSaveUserName: (String) -> Unit,
    onRegenerateId: () -> Unit
) {
    var confirmClear by remember { mutableStateOf(false) }
    var pendingAchvImport by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val achvExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use {
                    it.write(achievements.exportJson().toByteArray(Charsets.UTF_8))
                }
            }.isSuccess
            Toast.makeText(ctx, if (ok) "已导出成就数据" else "导出失败", Toast.LENGTH_SHORT).show()
        }
    }
    val achvImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                ctx.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                Toast.makeText(ctx, "读取文件失败", Toast.LENGTH_SHORT).show()
            } else {
                pendingAchvImport = text
            }
        }
    }
    val cardsExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use {
                    it.write(repo.exportCardsJson().toByteArray(Charsets.UTF_8))
                }
            }.isSuccess
            Toast.makeText(ctx, if (ok) "已导出卡片数据" else "导出失败", Toast.LENGTH_SHORT).show()
        }
    }
    val cardsImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                ctx.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                Toast.makeText(ctx, "读取卡片文件失败", Toast.LENGTH_SHORT).show()
            } else {
                scope.launch {
                    try {
                        val res = repo.importCardsJson(text)
                        achievements.ingestImportedCards(res.records)
                        Toast.makeText(
                            ctx,
                            "已合并卡片：LBJ ${res.lbj} 张，TDCS ${res.tdcs} 张",
                            Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Toast.makeText(ctx, e.message ?: "导入卡片失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空记录") },
            text = { Text("确定清空全部记录？收藏的卡片会保留；成就进度与统计不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClear()
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            }
        )
    }
    val pendingAchv = pendingAchvImport
    if (pendingAchv != null) {
        AlertDialog(
            onDismissRequest = { pendingAchvImport = null },
            title = { Text("导入成就数据") },
            text = {
                Text(
                    "合并：保留本机进度，解锁记录取并集、统计取较大值。\n" +
                        "覆盖：用导入的数据替换本机成就记录。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        Toast.makeText(
                            ctx, achievements.importState(pendingAchv, merge = true),
                            Toast.LENGTH_SHORT
                        ).show()
                        pendingAchvImport = null
                    }) { Text("合并") }
                    TextButton(onClick = {
                        Toast.makeText(
                            ctx, achievements.importState(pendingAchv, merge = false),
                            Toast.LENGTH_SHORT
                        ).show()
                        pendingAchvImport = null
                    }) { Text("覆盖") }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingAchvImport = null }) { Text("取消") }
            }
        )
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SectionTitle("机型") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("电台机型", fontWeight = FontWeight.SemiBold)
                    Text(
                        "固件工具、频率编辑器、电台设置按机型使用不同地址，" +
                            "未选择或选择 K10 时这三个工具不可用；K10 Pro 目前仅支持蓝牙接收记录。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    RadioModelChoice("K5/K6 V1", "K5 V1 · K 头写频线", radioModel == "v1") {
                        onRadioModel("v1")
                    }
                    RadioModelChoice("K1 / K5/K6 V3", "K1、K5/K6 V3 · Type-C 或 K 头", radioModel == "k1v3") {
                        onRadioModel("k1v3")
                    }
                    RadioModelChoice("K10 Pro", "内置蓝牙接收记录 · 暂不支持设备管理工具", radioModel == "k10") {
                        onRadioModel("k10")
                    }
                    if (radioModel.isEmpty()) {
                        Text(
                            "未选择机型：固件工具 / 频率编辑器 / 电台设置 暂不可用",
                            fontSize = 11.sp,
                            color = Color(0xFFC62828),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    } else if (radioModel == "k10") {
                        Text(
                            "K10 Pro：仅支持蓝牙接收记录，固件工具 / 频率编辑器 / 电台设置暂不可用",
                            fontSize = 11.sp,
                            color = Color(0xFF546E7A),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
        item { SectionTitle("连接") }
        val linkError = linkState as? LinkState.Error
        if (linkError != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        linkError.message,
                        color = Color(0xFFB3261E),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
        item {
            ConnectionCard(
                "蓝牙",
                "BLE 0xFF12 · K10 Pro\n" +
                    "K5V1、K1、K5V3 接蓝牙写频器",
                linkState, Transport.BLE, onOpenBle, onDisconnect
            )
        }
        item {
            ConnectionCard(
                "USB / K 头写频线",
                "Type-C 直连 115200 · K 头线 38400（CH340 / CP210x / FTDI / PL2303）",
                linkState, Transport.USB, onOpenUsb, onDisconnect
            )
        }
        item { SectionTitle("车次/经由数据") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("车次时刻与经由", fontWeight = FontWeight.SemiBold)
                            if (trainStatus.version.isNotEmpty()) {
                                Text(
                                    "版本 ${trainStatus.version}" +
                                        (if (trainStatus.built.isNotEmpty())
                                            " · ${trainStatus.built}" else ""),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    "${trainStatus.trainCount} 个车次" +
                                        (if (trainStatus.updatedAt > 0)
                                            " · 更新于 " + SimpleDateFormat(
                                                "yyyy/MM/dd HH:mm", Locale.getDefault()
                                            ).format(Date(trainStatus.updatedAt))
                                        else ""),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            } else {
                                Text(
                                    "尚未更新",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                        Button(
                            onClick = onUpdateTrainData,
                            enabled = !trainStatus.updating
                        ) { Text(if (trainStatus.updating) "更新中…" else "更新") }
                    }
                    if (trainStatus.updating) {
                        val pct = trainStatus.progressPercent
                        if (pct != null) {
                            LinearProgressIndicator(
                                progress = { pct.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(6.dp).padding(top = 8.dp)
                            )
                        }
                        if (trainStatus.progress.isNotEmpty()) {
                            Text(
                                trainStatus.progress,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                    val err = trainStatus.error
                    if (err != null) {
                        Text(
                            err,
                            fontSize = 11.sp,
                            color = Color(0xFFC62828),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    Text(
                        "数据来自 cr.xanyi.eu.org；更新后卡片底部可展开时刻与经由。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
        item { SectionTitle("地图") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("叠加铁路线路", fontWeight = FontWeight.SemiBold)
                        Text(
                            "OpenRailwayMap 轨道/信号图层，叠在高德底图上",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            "数据 © OpenStreetMap 贡献者 · 样式 © OpenRailwayMap",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    Switch(checked = railOverlay, onCheckedChange = onToggleRailOverlay)
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("底图字号", fontWeight = FontWeight.SemiBold)
                            Text(
                                "街道名/地名的字号，当前 " +
                                    "${(mapTextScale * 100).roundToInt()}%",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    Slider(
                        value = mapTextScale,
                        onValueChange = { onTextScale(it) },
                        valueRange = 0.5f..1.5f,
                        steps = 19,
                        colors = blueSliderColors(),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("50%", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Text("150%", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Text(
                        "调大后街道名更清楚，但高德只提供 256px 瓦片，倍率越高越软；" +
                            "列车标签用下面的滑杆。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("地图标签大小", fontWeight = FontWeight.SemiBold)
                            Text(
                                "列车车次气泡的字号，当前 ${mapLabelSizeSp.roundToInt()}sp",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        /* Same white rounded badge as on the map, so the slider
                         * has something to compare against. */
                        Box(
                            Modifier
                                .background(Color.White, RoundedCornerShape(8.dp))
                                .border(1.dp, Color(0xFFBEBEBE), RoundedCornerShape(8.dp))
                                .padding(
                                    horizontal = (mapLabelSizeSp * 0.5f).dp,
                                    vertical = (mapLabelSizeSp * 0.25f).dp
                                )
                        ) {
                            Text(
                                "D846",
                                fontSize = mapLabelSizeSp.sp,
                                color = Color(0xFF141414)
                            )
                        }
                    }
                    Slider(
                        value = mapLabelSizeSp,
                        onValueChange = { onLabelSize(it.roundToInt().toFloat()) },
                        valueRange = 8f..20f,
                        steps = 11,
                        colors = blueSliderColors(),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("8sp", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Text("20sp", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
        item {
            var cacheBytes by remember { mutableStateOf(-1L) }
            var confirmWipe by remember { mutableStateOf(false) }
            val ctx = LocalContext.current
            LaunchedEffect(Unit) {
                cacheBytes = withContext(Dispatchers.IO) { TileStore.diskSizeBytes() }
            }
            if (confirmWipe) {
                AlertDialog(
                    onDismissRequest = { confirmWipe = false },
                    title = { Text("清理地图缓存") },
                    text = { Text("删除已下载的地图瓦片？只会重新联网下载，不影响记录。") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmWipe = false
                            TileStore.clear()
                            cacheBytes = 0L
                        }) { Text("清理") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmWipe = false }) { Text("取消") }
                    }
                )
            }
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("地图缓存", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (cacheBytes < 0) "统计中…"
                                else "${formatBytes(cacheBytes)} / 上限 512 MB",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        OutlinedButton(onClick = { confirmWipe = true }) { Text("清理") }
                    }
                    Text(
                        "浏览过的瓦片会存到手机上，切回地图时不再重新下载；" +
                            "超过上限时自动删除最旧的。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
        item { SectionTitle("通知") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("车次通知", fontWeight = FontWeight.SemiBold)
                            Text(
                                "只推送解码完全正确的记录（无 ?，短报文+详情齐全）",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Switch(checked = notifyEnabled, onCheckedChange = onToggleNotify)
                    }
                    if (notifyEnabled) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "仅新车次",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    "同一车次每天只提醒一次；关闭后每条完整记录都提醒",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            Switch(
                                checked = notifyNewOnly,
                                onCheckedChange = onToggleNotifyNewOnly
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "仅关键词提醒",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    "可添加多个车型或车号、车次关键词，例如 DJ、66666，点击关键词移除",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            Switch(
                                checked = notifyKeywordOnly,
                                onCheckedChange = onToggleNotifyKeywordOnly
                            )
                        }
                        if (notifyKeywordOnly) {
                            var keywordField by remember { mutableStateOf(KeywordField.MODEL) }
                            var keywordInput by remember { mutableStateOf("") }
                            var fieldMenuOpen by remember { mutableStateOf(false) }
                            val trimmedKeyword = keywordInput.trim()
                            val duplicateKeyword = notifyKeywords.any {
                                it.kind == keywordField &&
                                    it.text.equals(trimmedKeyword, ignoreCase = true)
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(top = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box {
                                    OutlinedButton(
                                        onClick = { fieldMenuOpen = true },
                                        contentPadding = PaddingValues(
                                            horizontal = 10.dp, vertical = 0.dp
                                        ),
                                        modifier = Modifier.height(56.dp)
                                    ) {
                                        Text(keywordField.label, fontSize = 13.sp)
                                        Icon(
                                            Icons.Default.ArrowDropDown,
                                            contentDescription = "选择关键词类型",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = fieldMenuOpen,
                                        onDismissRequest = { fieldMenuOpen = false }
                                    ) {
                                        KeywordField.entries.forEach { f ->
                                            DropdownMenuItem(
                                                text = { Text(f.label) },
                                                onClick = {
                                                    keywordField = f
                                                    fieldMenuOpen = false
                                                }
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = keywordInput,
                                    onValueChange = { keywordInput = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    placeholder = { Text("输入关键词", fontSize = 13.sp) },
                                    textStyle = MaterialTheme.typography.bodyMedium
                                )
                                Button(
                                    onClick = {
                                        if (onAddNotifyKeyword(keywordField, keywordInput)) {
                                            keywordInput = ""
                                        }
                                    },
                                    enabled = trimmedKeyword.isNotEmpty() && !duplicateKeyword,
                                    contentPadding = PaddingValues(
                                        horizontal = 12.dp, vertical = 0.dp
                                    ),
                                    modifier = Modifier.height(56.dp)
                                ) { Text("添加", fontSize = 13.sp) }
                            }
                            if (duplicateKeyword) {
                                Text(
                                    "这个关键词已经添加过了",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            if (notifyKeywords.isNotEmpty()) {
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(top = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    notifyKeywords.forEach { kw ->
                                        FilterChip(
                                            selected = false,
                                            onClick = { onRemoveNotifyKeyword(kw) },
                                            label = {
                                                Text(
                                                    "${kw.kind.label} ${kw.text} ×",
                                                    fontSize = 12.sp
                                                )
                                            }
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    "还没有关键词；添加后只有命中的记录会提醒。",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "检查通知声音",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onTestNotify,
                                enabled = notifyPermission,
                                contentPadding = PaddingValues(0.dp)
                            ) { Text("测试通知") }
                        }
                        if (!notifyPermission) {
                            Text(
                                "系统通知权限未开启，下面的按钮去开启。",
                                fontSize = 12.sp,
                                color = Color(0xFFC62828),
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            TextButton(
                                onClick = {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(
                                                Settings.EXTRA_APP_PACKAGE,
                                                ctx.packageName
                                            )
                                    )
                                },
                                contentPadding = PaddingValues(0.dp)
                            ) { Text("打开系统通知设置") }
                        }
                    }
                    Text(
                        "通知依赖 App 在后台运行；锁屏时也能收到。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
        item { SectionTitle("成就数据") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("成就数据", fontWeight = FontWeight.SemiBold)
                    Text(
                        "用户名在成就页点「用户：未设置用户名」修改；这里只保留导入、导出。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { achvExportLauncher.launch("lbj-achievements.json") },
                            modifier = Modifier.weight(1f)
                        ) { Text("导出成就") }
                        OutlinedButton(
                            onClick = { achvImportLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) { Text("导入成就") }
                    }
                    Text(
                        "成就进度、统计与达成次数只保存在本机（achievements_state.json），" +
                            "清空记录不会清除成就。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
        item { SectionTitle("卡片数据") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("LBJ / TDCS 接收卡片", fontWeight = FontWeight.SemiBold)
                    Text(
                        "导出为 JSON，可在网页版或另一台手机合并导入；只合并、不覆盖。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { cardsExportLauncher.launch("lbj-cards.json") },
                            modifier = Modifier.weight(1f)
                        ) { Text("导出卡片") }
                        OutlinedButton(
                            onClick = { cardsImportLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) { Text("导入合并卡片") }
                    }
                }
            }
        }
        item { SectionTitle("显示") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("显示仅原始码卡片", fontWeight = FontWeight.SemiBold)
                        Text(
                            "关闭后只显示含短报文或详情的记录",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    Switch(checked = showRawOnly, onCheckedChange = onToggleRawOnly)
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("显示调试日志", fontWeight = FontWeight.SemiBold)
                        Text(
                            "记录页下方的接收/合并日志，默认关闭",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    Switch(checked = showDebug, onCheckedChange = onToggleDebug)
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("清空全部记录") }
                Text(
                    "收藏的卡片不会被清空；成就进度与统计不受影响",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
        item { SectionTitle("诊断") }
        item {
            val debug by RailDebug.state.collectAsState()
            val clipboard = LocalClipboardManager.current
            val ctx = LocalContext.current
            val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        "收 ${debug.bodies} · 记录 ${debug.records} · 推送 ${debug.pushes} · 轮询 ${debug.polls}",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (debug.drops > 0) Color(0xFFC62828)
                        else Color(0xFF37474F)
                    )
                    Text(
                        "空轮询 ${debug.emptyBodies} · 电台丢弃 ${debug.drops} · 最后数据 " +
                            if (debug.lastBodyMs == 0L) "--"
                            else clock.format(Date(debug.lastBodyMs)),
                        fontSize = 12.sp,
                        color = if (debug.drops > 0) Color(0xFFC62828)
                        else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    /* 已发 vs 收到：差 1 且无坏帧 = 电台没回应答；有坏帧 =
                     * 线上丢了字节（K 头 TXE 超时会跳字节）。 */
                    Text(
                        "已发轮询 ${debug.pollsSent} · 收到 ${debug.polls + debug.pushes}" +
                            " · 坏帧 ${debug.badFrames}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (debug.badFrames > 0) Color(0xFFE65100)
                        else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    if (debug.lastNote.isNotEmpty()) {
                        Text(
                            debug.lastNote,
                            fontSize = 12.sp,
                            color = Color(0xFFC62828),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(RailDebug.dump()))
                                Toast.makeText(
                                    ctx, "日志已复制", Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) { Text("复制日志") }
                        OutlinedButton(onClick = { RailDebug.clear() }) { Text("清空日志") }
                    }
                }
            }
        }
        item { SectionTitle("关于") }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("检查更新", fontWeight = FontWeight.SemiBold)
                            Text(
                                "当前版本 ${BuildConfig.VERSION_NAME}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Button(onClick = onCheckUpdate, enabled = !checkingUpdate) {
                            Text(if (checkingUpdate) "检查中…" else "检查")
                        }
                    }
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("交流反馈", fontWeight = FontWeight.SemiBold)
                        Text(
                            "发邮件到 troilus@outlook.com",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    OutlinedButton(onClick = onFeedback) { Text("发邮件") }
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE3EAF3))
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "LBJ固件伴侣 ${BuildConfig.VERSION_NAME}",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "K1 / K5 V3 可走 USB Type-C 直连或 K 头写频线；K10 Pro 可走蓝牙或 USB。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        "K 头线需 CH340 / CP210x / FTDI / PL2303，38400 8N1；" +
                        "Type-C 直连为 115200。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        "固件需支持 0x0740 RAIL 监视。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun ConnectionCard(
    title: String,
    subtitle: String,
    linkState: LinkState,
    transport: Transport,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val connected = linkState as? LinkState.Connected
    val active = connected?.transport == transport
    val connecting = linkState is LinkState.Connecting &&
            linkState.transport == transport
    val otherActive = connected != null && !active
    val otherBusy = otherActive ||
            (linkState is LinkState.Connecting && linkState.transport != transport)
    val status = when {
        active && connected != null -> {
            val c = connected
            buildString {
                append(c.name)
                if (c.version.isNotEmpty()) append(" · ").append(c.version)
            }
        }
        connecting -> "连接中…"
        else -> "未连接"
    }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE3EAF3))
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (transport == Transport.BLE) {
                        Icons.Filled.Bluetooth
                    } else {
                        Icons.Filled.Usb
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Text(
                        status,
                        fontSize = 12.sp,
                        color = if (active) Color(0xFF2E7D32)
                        else MaterialTheme.colorScheme.outline
                    )
                }
                if (active || connecting) {
                    Button(onClick = onDisconnect) { Text("断开") }
                } else {
                    Button(onClick = onConnect, enabled = !otherBusy) {
                        Text("连接")
                    }
                }
            }
            Text(
                subtitle,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (otherBusy) {
                Text(
                    if (otherActive) "请先断开当前连接" else "另一种连接正在建立…",
                    fontSize = 12.sp,
                    color = Color(0xFFFB8C00),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

private fun usbDeviceName(device: UsbDevice): String = try {
    device.productName?.takeIf { it.isNotBlank() }
        ?: String.format(
            Locale.US, "USB %04X:%04X",
            device.vendorId, device.productId
        )
} catch (_: Exception) {
    String.format(Locale.US, "USB %04X:%04X", device.vendorId, device.productId)
}

/** Mirrors UsbRailLink.tag() without needing the link instance in the UI. */
private fun usbDeviceTag(device: UsbDevice): String = when {
    device.vendorId == 0x36B7 -> "USB-C 直连 · 115200"
    device.vendorId in SERIAL_CHIP_VENDORS -> "K 头写频线 · 38400"
    else -> "USB 串口"
}

private val SERIAL_CHIP_VENDORS =
    setOf(0x1A86, 0x10C4, 0x0403, 0x067B)

private val BlueWhiteScheme = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF0D3C7A),
    secondary = Color(0xFF4A6FA5),
    onSecondary = Color.White,
    /* FilterChip's selected fill and Slider's inactive track both come from
     * secondaryContainer; the Material default is lavender, which is the
     * purple the blue-white theme kept showing. */
    secondaryContainer = Color(0xFFD6E4FF),
    onSecondaryContainer = Color(0xFF0D3C7A),
    tertiary = Color(0xFF4C6A85),
    onTertiary = Color.White,
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF1A1C1E),
    surface = Color.White,
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFEDF2F9),
    onSurfaceVariant = Color(0xFF44546A),
    surfaceTint = Color(0xFF1565C0),
    /* Dialogs, sheets and menus paint with the surface container ramp, whose
     * defaults are also purple-tinted. */
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F9FC),
    surfaceContainer = Color(0xFFF1F5FA),
    surfaceContainerHigh = Color(0xFFEDF2F9),
    surfaceContainerHighest = Color(0xFFE7EEF7),
    outline = Color(0xFF8FA3B8),
    outlineVariant = Color(0xFFD8E2EE),
    error = Color(0xFFB3261E),
    onError = Color.White
)

@Composable
private fun blueSliderColors(): SliderColors = SliderDefaults.colors(
    thumbColor = Color(0xFF1565C0),
    activeTrackColor = Color(0xFF1565C0),
    activeTickColor = Color.White,
    /* The Material default here is lavender; keep both settings sliders blue. */
    inactiveTrackColor = Color(0xFFD6E4FF),
    inactiveTickColor = Color(0xFF7FA6D6)
)

@Composable
private fun LbjTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = BlueWhiteScheme, content = content)
}
