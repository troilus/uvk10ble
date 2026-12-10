package com.troilus.uvk10rail

import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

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

/** Map recenter request.  seq guards against re-centering on every recomposition. */
private data class MapCenter(val lat: Double, val lon: Double, val seq: Int)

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
    var mapCenter by remember { mutableStateOf<MapCenter?>(null) }
    var centerSeq by remember { mutableIntStateOf(0) }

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
                title = { Text("列车预警|车次号校核") },
                actions = {
                    Text(
                        when (bleState) {
                            is BleManager.BleState.Connected -> "●"
                            is BleManager.BleState.Connecting -> "◌"
                            is BleManager.BleState.Scanning -> "◌"
                            is BleManager.BleState.Error -> "⚠"
                            else -> "○"
                        },
                        color = if (bleState is BleManager.BleState.Connected) Color.Green
                                else MaterialTheme.colorScheme.outline,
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
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("地图") })
            }
            when (tab) {
                0 -> RailListSub(
                    records = records,
                    onClear = onClear,
                    onJumpToMap = { rec ->
                        val lat = rec.latitude
                        val lon = rec.longitude
                        if (lat != null && lon != null) {
                            centerSeq += 1
                            mapCenter = MapCenter(lat, lon, centerSeq)
                            tab = 1
                        }
                    }
                )
                1 -> RailMapSub(
                    records = records,
                    version = version,
                    centerRequest = mapCenter
                )
            }
        }
    }
}

private data class RailField(val key: String, val value: String)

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
            RailField("计长", if (rec.length10 > 0)
                String.format(Locale.US, "%.1f", rec.length10 / 10.0) else "--"),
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
private fun RailFieldRow(f: RailField) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(f.key, color = MaterialTheme.colorScheme.outline,
            style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        Text(if (f.value.isEmpty()) "--" else f.value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun RailListSub(records: List<RailRecord>, onClear: () -> Unit, onJumpToMap: (RailRecord) -> Unit) {
    if (records.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text("暂无列车预警/车次号校核记录\n连接蓝牙后实时出现",
                color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onClear) { Text("清空") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(records, key = { it.id }) { r ->
                val located = r.kind == RailRecord.Kind.LBJ &&
                        r.latitude != null && r.longitude != null
                Card(Modifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .fillMaxWidth()
                    .then(if (located) Modifier.clickable { onJumpToMap(r) } else Modifier)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (r.kind == RailRecord.Kind.LBJ) "列车预警" else "车次号校核",
                                color = if (r.kind == RailRecord.Kind.LBJ) Color(0xFF1565C0)
                                        else Color(0xFF6A1B9A),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (r.quality == 1) {
                                Spacer(Modifier.width(6.dp))
                                Text("低质量", color = Color(0xFFFF8F00),
                                    style = MaterialTheme.typography.bodySmall)
                            } else if (r.quality == 2) {
                                Spacer(Modifier.width(6.dp))
                                Text("仅原始", color = Color(0xFFFF8F00),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Spacer(Modifier.weight(1f))
                            Text(java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                .format(java.util.Date(r.timeMs)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline)
                            if (r.rssi > -128) {
                                Spacer(Modifier.width(4.dp))
                                Text("${r.rssi}dBm", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(r.displayTrain, style = MaterialTheme.typography.titleMedium)
                            if (r.kind == RailRecord.Kind.LBJ && r.direction != "--") {
                                Spacer(Modifier.width(6.dp))
                                Text(r.direction, color = MaterialTheme.colorScheme.outline,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            if (r.trainType.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                Text(r.trainType, color = MaterialTheme.colorScheme.outline,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            if (r.speed != "-") {
                                Spacer(Modifier.width(6.dp))
                                Text("${r.speed} km/h", color = MaterialTheme.colorScheme.outline,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            if (located) {
                                Spacer(Modifier.width(6.dp))
                                Text("●", color = Color(0xFF2E7D32),
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        val fields = railFields(r)
                        val mid = (fields.size + 1) / 2
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Column(Modifier.weight(1f)) {
                                fields.take(mid).forEach { RailFieldRow(it) }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                fields.drop(mid).forEach { RailFieldRow(it) }
                            }
                        }
                        if (r.rawBlocks.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                Text("原始", color = MaterialTheme.colorScheme.outline,
                                    style = MaterialTheme.typography.bodySmall)
                                r.rawBlocks.forEach { page ->
                                    Text(page, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.outline)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RailMapSub(records: List<RailRecord>, version: Int, centerRequest: MapCenter?) {
    var selectedTrain by remember { mutableStateOf<String?>(null) }
    val tracks = remember(records, version) {
        records.filter { it.kind == RailRecord.Kind.LBJ &&
                it.latitude != null && it.longitude != null }
            .groupBy { it.displayTrain }
            .map { (no, list) ->
                RailMapView.TrainTrack(no, list.sortedBy { it.timeMs }.map {
                    RailMapView.Fix(it.latitude!!, it.longitude!!, it.timeMs)
                })
            }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            AndroidView(factory = { ctx -> RailMapView(ctx) }, modifier = Modifier.fillMaxSize()) { view ->
                view.setTracks(tracks)
                view.onTrainSelected = { selectedTrain = it }
                if (centerRequest != null && view.appliedCenterSeq != centerRequest.seq) {
                    view.setCenter(centerRequest.lat, centerRequest.lon)
                    view.appliedCenterSeq = centerRequest.seq
                }
            }
            if (tracks.isEmpty()) {
                Text("暂无列车定位（仅列车预警详情含经纬度）",
                    color = MaterialTheme.colorScheme.outline,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
            }
        }
        if (selectedTrain != null) {
            Row(Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("已选：$selectedTrain", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { selectedTrain = null }) { Text("关闭") }
            }
        }
    }
}
