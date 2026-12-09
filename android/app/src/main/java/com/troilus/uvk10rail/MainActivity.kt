package com.troilus.uvk10rail

import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var ble: BleManager
    private lateinit var repo: RailRepository
    private var scannedDevices = mutableStateListOf<Pair<String, BluetoothDevice>>()
    private var showDevices = mutableStateOf(false)

    private val requestPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startScan() else
            Toast.makeText(this, "需要蓝牙权限才能连接电台", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ble = BleManager(applicationContext)
        repo = RailRepository(applicationContext)

        // Consume decoded frames: 0x0744 push and 0x0741 poll reply both carry
        // the same rail body; feed everything into the repository.
        lifecycleScope.launch {
            ble.frames.collect { f ->
                if (f.cmd == BleProtocol.IND_RAIL_PUSH || f.cmd == BleProtocol.REP_RAIL_POLL) {
                    repo.ingest(BleProtocol.parseRailBody(f.body))
                }
            }
        }

        setContent {
            MaterialTheme {
                RailScreen(
                    repo = repo,
                    bleState = ble.state.collectAsState().value,
                    showDevices = showDevices.value,
                    devices = scannedDevices.toList(),
                    onScan = { ensurePermissionsThenScan() },
                    onPoll = { lifecycleScope.launch { try { ble.pollRail() } catch (_: Exception) {} } },
                    onClear = { repo.clear() },
                    onConnect = { connect(it) },
                    onDismissDevices = { showDevices.value = false }
                )
            }
        }
    }

    private fun ensurePermissionsThenScan() {
        val needed = ble.requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) requestPerms.launch(needed.toTypedArray())
        else startScan()
    }

    private fun startScan() {
        showDevices.value = true
        scannedDevices.clear()
        ble.startScan { dev ->
            val name = try { dev.name ?: "未知设备" } catch (e: Exception) { "未知设备" }
            if (scannedDevices.none { it.first == name } && scannedDevices.size < 30) {
                scannedDevices.add(name to dev)
            }
        }
    }

    private fun connect(device: BluetoothDevice) {
        showDevices.value = false
        ble.connect(device)
        lifecycleScope.launch {
            while (ble.state.value !is BleManager.BleState.Connected) delay(200)
            try { ble.handshake() } catch (_: Exception) {}
            while (ble.state.value is BleManager.BleState.Connected) {
                delay(2000)
                try { ble.pollRail() } catch (_: Exception) {}
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RailScreen(
    repo: RailRepository,
    bleState: BleManager.BleState,
    showDevices: Boolean,
    devices: List<Pair<String, BluetoothDevice>>,
    onScan: () -> Unit,
    onPoll: () -> Unit,
    onClear: () -> Unit,
    onConnect: (BluetoothDevice) -> Unit,
    onDismissDevices: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    val records by repo.records.collectAsState()
    val version by repo.version.collectAsState()

    if (showDevices) {
        AlertDialog(
            onDismissRequest = onDismissDevices,
            title = { Text("选择电台") },
            text = {
                if (devices.isEmpty()) Text("扫描中…")
                else LazyColumn {
                    items(devices) { (name, dev) ->
                        TextButton(onClick = { onConnect(dev) }) {
                            Text(name, Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismissDevices) { Text("取消") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("UVK10 RAIL") },
                actions = {
                    Text(
                        when (bleState) {
                            is BleManager.BleState.Connected -> "● 已连接"
                            is BleManager.BleState.Connecting -> "◌ 连接中"
                            is BleManager.BleState.Scanning -> "◌ 扫描中"
                            is BleManager.BleState.Error -> "⚠ 错误"
                            else -> "○ 未连接"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    IconButton(onClick = onScan) { Text("连") }
                    IconButton(onClick = onPoll) { Text("刷") }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("记录") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("RAILMAP") })
            }
            when (tab) {
                0 -> RailListSub(records, onClear)
                1 -> RailMapSub(records, version)
            }
        }
    }
}

@Composable
fun RailListSub(records: List<RailRecord>, onClear: () -> Unit) {
    if (records.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text("暂无 LBJ/TDCS 记录\n连接蓝牙后实时出现", color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onClear) { Text("清空") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(records, key = { it.id }) { r ->
                Card(Modifier.padding(horizontal = 8.dp, vertical = 4.dp).fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (r.kind == RailRecord.Kind.LBJ) "LBJ" else "TDCS",
                                color = if (r.kind == RailRecord.Kind.LBJ)
                                    MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                            Spacer(Modifier.width(8.dp))
                            Text(r.trainNo, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.width(8.dp))
                            Text(r.direction)
                            Spacer(Modifier.weight(1f))
                            Text(java.text.SimpleDateFormat("HH:mm:ss").format(java.util.Date(r.timeMs)),
                                color = MaterialTheme.colorScheme.outline)
                        }
                        if (r.speed != "-" || r.km != "-") {
                            Text("速度 ${r.speed} km/h   公里 ${r.km}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (r.model != "--" || r.routeName.isNotEmpty()) {
                            Text("${r.model}  ${r.routeName}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (r.latitude != null) {
                            Text("有定位", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RailMapSub(records: List<RailRecord>, version: Int) {
    val tracks = remember(records, version) {
        records.filter { it.kind == RailRecord.Kind.LBJ && it.latitude != null && it.longitude != null }
            .groupBy { it.trainNo }
            .map { (no, list) ->
                RailMapView.TrainTrack(no, list.sortedBy { it.timeMs }.map {
                    RailMapView.Fix(it.latitude!!, it.longitude!!, it.timeMs)
                })
            }
    }
    if (tracks.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text("暂无列车定位（仅 LBJ 详情含经纬度）", color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    AndroidView(factory = { ctx -> RailMapView(ctx) }, modifier = Modifier.fillMaxSize()) { view ->
        view.setTracks(tracks)
    }
}
