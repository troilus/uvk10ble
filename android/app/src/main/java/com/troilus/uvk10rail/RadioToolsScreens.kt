package com.troilus.uvk10rail

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * 固件工具 / 电台设置 / 频率编辑器 (测试版).
 *
 * All three talk to the radio through RadioToolLink, which owns the USB
 * device exclusively: the receive link is disconnected first, and the tool
 * link is closed when the screen leaves the composition.
 */

private const val TOOL_BLUE = 0xFF1565C0
private const val TOOL_BORDER = 0xFFE3EAF3
private const val TOOL_MUTED = 0xFF546E7A

/** Where a tool page talks to the radio: USB (a remembered device) or the
 *  live K-head BLE bridge.  [onPrepare] takes the link (USB disconnect or BLE
 *  receive poll paused); [onFinished] runs when the page leaves the
 *  composition with `keepLink = false` after BLE bootloader flashing. */
internal class ToolTarget(
    val device: UsbDevice?,
    val ble: BleManager?,
    val blockedReason: String?,
    val model: String,
    val onPrepare: () -> Unit,
    val onFinished: (Boolean) -> Unit
)

/* ----------------------------- shared bits ------------------------------ */

private fun readUri(context: Context, uri: Uri): ByteArray? = try {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
} catch (_: Exception) {
    null
}

private fun writeUri(context: Context, uri: Uri, bytes: ByteArray): Boolean = try {
    val out = context.contentResolver.openOutputStream(uri) ?: return false
    out.use { it.write(bytes) }
    true
} catch (_: Exception) {
    false
}

private fun familyTitle(family: String): String = when (family) {
    "k1" -> "K1 / K5 V3"
    "k5" -> "K5/K6 V1"
    "k10" -> "K10 Pro（不支持）"
    else -> "未知机型"
}

@Composable
private fun ToolCard(
    title: String,
    body: String,
    action: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onOnline: (() -> Unit)? = null,
    onlineLoading: Boolean = false,
    onlineLabel: String = "线上加载",
    content: @Composable ColumnScope.() -> Unit = {}
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(TOOL_BORDER)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(body, fontSize = 12.sp, color = Color(TOOL_MUTED))
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = onClick, enabled = enabled) { Text(action) }
                if (onOnline != null) {
                    OutlinedButton(
                        onClick = onOnline,
                        enabled = enabled && !onlineLoading
                    ) { Text(onlineLabel) }
                    if (onlineLoading) {
                        CircularProgressIndicator(
                            Modifier.width(16.dp).height(16.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun ToolStatus(
    busy: Boolean,
    progress: Float?,
    message: String,
    error: String?
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        if (busy) {
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp))
            }
            Spacer(Modifier.height(4.dp))
        }
        if (message.isNotEmpty()) {
            Text(message, fontSize = 12.sp, color = Color(TOOL_MUTED))
        }
        if (error != null) {
            Text(error, fontSize = 12.sp, color = Color(0xFFC62828))
        }
    }
}

/** Connect the tool link, disconnecting the receive session first if needed. */
private suspend fun openToolLink(
    link: RadioToolLink,
    target: ToolTarget
): String {
    if (link.isOpen) return link.version
    target.blockedReason?.let { throw IllegalStateException(it) }
    val bridge = target.ble
    if (bridge != null) {
        target.onPrepare()
        delay(300)
        return withContext(Dispatchers.IO) { link.connectBle(bridge) }
    }
    val device = target.device
        ?: throw IllegalStateException("先在“设置 → 连接”里用 USB 或 K 头蓝牙连接一次电台")
    target.onPrepare()
    delay(250)
    return withContext(Dispatchers.IO) { link.connect(device) }
}

/* --------------------------- firmware tools ----------------------------- */

@Composable
internal fun FirmwareToolsScreen(target: ToolTarget) {
    val model = target.model
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = remember { RadioToolLink(context) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf("") }
    var bleUsed by remember { mutableStateOf(false) }
    var keepBle by remember { mutableStateOf(true) }

    /* Online lists: only firmware needs the GitHub listing; the fonts and the
     * two tables have fixed names and are downloaded directly. */
    var onlineKind by remember { mutableStateOf("") }
    var onlineFirmware by remember { mutableStateOf<List<FirmwareEntry>>(emptyList()) }
    var onlineLoading by remember { mutableStateOf(false) }
    var showAllFirmware by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            link.close()
            if (bleUsed) target.onFinished(keepBle)
        }
    }

    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingKind by remember { mutableStateOf("") }
    var pendingName by remember { mutableStateOf("") }

    val openDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val bytes = readUri(context, uri)
            if (bytes == null) {
                error = "读取文件失败"
            } else {
                pendingBytes = bytes
                pendingName = uri.lastPathSegment ?: "文件"
            }
        }
    }

    val saveDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val bytes = pendingBytes
        if (uri != null && bytes != null) {
            error = if (writeUri(context, uri, bytes)) null else "写入文件失败"
            if (error == null) message = "已导出 ${pendingName}（${bytes.size} 字节）"
        }
    }

    fun start(block: suspend (RadioToolLink) -> String) {
        if (busy) return
        busy = true
        error = null
        message = ""
        progress = null
        scope.launch {
            try {
                val l: RadioToolLink = if (link.isOpen) link else {
                    withContext(Dispatchers.IO) { openToolLink(link, target) }
                    if (link.isBle) bleUsed = true
                    link
                }
                info = "已连接：${link.version}（${familyTitle(link.firmwareFamily)}）· ${link.transportLabel}"
                message = withContext(Dispatchers.IO) { block(l) }
            } catch (e: Exception) {
                error = e.message ?: "操作失败"
            } finally {
                busy = false
                progress = null
            }
        }
    }

    /* Download one online file, then hand it to the same write path as a
     * local file pick. */
    fun fetch(path: String, kind: String, expected: Long) {
        if (busy) return
        busy = true
        error = null
        message = "下载中…"
        progress = 0f
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    RemoteAssets.download(context, path, expected) { p -> progress = p }
                }
                pendingKind = kind
                pendingName = path.substringAfterLast('/')
                pendingBytes = bytes
                message = "已下载 ${pendingName}（${bytes.size} 字节）"
            } catch (e: Exception) {
                error = e.message ?: "下载失败"
            } finally {
                busy = false
                progress = null
            }
        }
    }

    fun loadFirmwareList(force: Boolean = false) {
        if (onlineLoading) return
        onlineLoading = true
        error = null
        scope.launch {
            try {
                val files = withContext(Dispatchers.IO) {
                    RemoteAssets.list(context, "archive", force)
                }
                onlineFirmware = RemoteAssets.firmware(files, model)
                if (onlineFirmware.isEmpty()) error = "线上没有匹配当前机型的固件"
            } catch (e: Exception) {
                error = e.message ?: "获取固件列表失败"
            } finally {
                onlineLoading = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
            border = BorderStroke(1.dp, Color(0xFFFFE082))
        ) {
            Text(
                "测试版：写入前请保持电量、不要拔线；刷机需要关机后按住 PTT 开机进入 bootloader。" +
                    "K 头蓝牙适配器也能用，但比 USB 慢（字库约 3–5 分钟），期间请保持 App 在前台。",
                fontSize = 12.sp,
                color = Color(0xFF8D6E63),
                modifier = Modifier.padding(12.dp)
            )
        }
        val blocked = target.blockedReason
        if (blocked != null) {
            Text(blocked, fontSize = 12.sp, color = Color(0xFFC62828))
        }
        if (info.isNotEmpty()) {
            Text(info, fontSize = 12.sp, color = Color(0xFF2E7D32))
        }
        ToolStatus(busy, progress, message, error)

        ToolCard(
            title = "刷固件",
            body = if (model == "v1") {
                "K5/K6 V1：旧 bootloader（268 B 页），支持 .packed.bin 或裸 bin。"
            } else {
                "K1 / K5 V3：0x0519 每页 256 B，裸 bin（packed 会自动解包）。"
            },
            action = "选择本地固件",
            enabled = !busy,
            onClick = {
                pendingKind = "fw"
                openDoc.launch(arrayOf("application/octet-stream", "*/*"))
            },
            onOnline = {
                if (onlineKind == "fw") {
                    onlineKind = ""
                } else {
                    onlineKind = "fw"
                    if (onlineFirmware.isEmpty()) loadFirmwareList()
                }
            },
            onlineLoading = onlineLoading,
            onlineLabel = "线上固件"
        ) {
            if (onlineKind == "fw") {
                val shown = if (showAllFirmware) onlineFirmware else onlineFirmware.take(5)
                if (onlineFirmware.isEmpty() && !onlineLoading) {
                    Text(
                        "没有列表，可以刷新或直接选本地文件。",
                        fontSize = 12.sp,
                        color = Color(TOOL_MUTED)
                    )
                }
                for (entry in shown) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) {
                                fetch(
                                    "archive/" + entry.name,
                                    "fw",
                                    entry.size
                                )
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.display(), fontSize = 13.sp)
                            Text(
                                formatBytes(entry.size),
                                fontSize = 11.sp,
                                color = Color(TOOL_MUTED)
                            )
                        }
                        if (entry.suffix.isNotEmpty()) {
                            Text(
                                "测试",
                                fontSize = 10.sp,
                                color = Color(0xFFC62828),
                                modifier = Modifier
                                    .border(
                                        1.dp,
                                        Color(0xFFEF9A9A),
                                        RoundedCornerShape(3.dp)
                                    )
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(TOOL_BORDER)))
                }
                Row {
                    TextButton(
                        onClick = { loadFirmwareList(force = true) },
                        enabled = !onlineLoading && !busy
                    ) { Text("刷新列表", fontSize = 12.sp) }
                    if (onlineFirmware.size > 5) {
                        TextButton(onClick = { showAllFirmware = !showAllFirmware }) {
                            Text(
                                if (showAllFirmware) "只看最新 5 个"
                                else "显示全部 ${onlineFirmware.size} 个",
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }

        ToolCard(
            title = "刷字库",
            body = if (model == "v1") {
                "K5/K6 V1 不支持外置 flash 字库写入。"
            } else {
                "16×16 → 0x18E000（261,696 B）；8×8 → 0x1CE000（65,424 B）。"
            },
            action = "选择本地字库",
            enabled = !busy && model != "v1",
            onClick = {
                pendingKind = "font"
                openDoc.launch(arrayOf("application/octet-stream", "*/*"))
            },
            onOnline = {
                onlineKind = if (onlineKind == "font") "" else "font"
            },
            onlineLabel = "线上字库"
        ) {
            if (onlineKind == "font") {
                for ((label, path) in RemoteAssets.FONTS) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (busy) Color(TOOL_MUTED) else Color(TOOL_BLUE),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { fetch(path, "font", -1L) }
                            .padding(vertical = 9.dp)
                    )
                }
            }
        }

        ToolCard(
            title = "刷车型车次表",
            body = if (model == "v1") {
                "K5/K6 V1 不支持外置 flash 表写入。"
            } else {
                "train-types.bin（LBJT，0x162000）/ loco-models.bin（LBJM，0x163000），各 4 KB。"
            },
            action = "选择本地表文件",
            enabled = !busy && model != "v1",
            onClick = {
                pendingKind = "table"
                openDoc.launch(arrayOf("application/octet-stream", "*/*"))
            },
            onOnline = {
                onlineKind = if (onlineKind == "table") "" else "table"
            },
            onlineLabel = "线上表文件"
        ) {
            if (onlineKind == "table") {
                for ((label, path) in RemoteAssets.TABLES) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (busy) Color(TOOL_MUTED) else Color(TOOL_BLUE),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { fetch(path, "table", 4096L) }
                            .padding(vertical = 9.dp)
                    )
                }
            }
        }

        ToolCard(
            title = "导出校准",
            body = if (model == "v1") {
                "读取 0x1E00 起 512 B，导出 .bin。不做导入恢复。"
            } else {
                "读取 0xB000 起 512 B，导出 .bin。不做导入恢复。"
            },
            action = "读取并导出",
            enabled = !busy,
            onClick = {
                start { l ->
                    val base = if (model == "v1") 0x1E00 else 0xB000
                    val bytes = l.readEeprom(base, 512)
                    pendingKind = "calib"
                    pendingBytes = bytes
                    pendingName = "calib-${base.toString(16)}.bin"
                    saveDoc.launch("calib-${base.toString(16)}.bin")
                    "已读取 512 字节校准数据"
                }
            }
        )
    }

    /* The firmware / font / table selection completes above; act on it. */
    LaunchedEffect(pendingBytes, pendingKind) {
        val bytes = pendingBytes ?: return@LaunchedEffect
        val kind = pendingKind
        pendingBytes = null
        if (kind == "calib") return@LaunchedEffect
        if (kind == "fw") {
            busy = true
            error = null
            message = ""
            progress = null
            scope.launch {
                try {
                    message = withContext(Dispatchers.IO) {
                        flashFirmwareInBootloader(
                            context = context,
                            target = target,
                            fileBytes = bytes,
                            onProgress = { progress = it },
                            onMessage = { message = it },
                            link = link,
                            onBleBootloader = {
                                bleUsed = true
                                keepBle = false
                            }
                        )
                    }
                } catch (e: Exception) {
                    error = e.message ?: "刷写失败"
                } finally {
                    busy = false
                    progress = null
                }
            }
            return@LaunchedEffect
        }
        start { l ->
            when (kind) {
                "font" -> {
                    /* The official .fon files carry one trailing CRLF the
                     * firmware never stores. */
                    var font = bytes
                    if (font.size != 261696 && font.size != 65424 &&
                        font.size >= 2 &&
                        (font.size == 261698 || font.size == 65426)
                    ) {
                        font = font.copyOf(font.size - 2)
                    }
                    require(font.size == 261696 || font.size == 65424) {
                        "字库大小不支持：${bytes.size} 字节"
                    }
                    flashRegion(
                        l,
                        font,
                        listOf(0x18E000 to 0x3FE40, 0x1CE000 to 0xFF90),
                        { p -> progress = p },
                        "字库"
                    )
                }
                "table" -> {
                    require(bytes.size == 4096) { "表文件应为 4096 字节，实际 ${bytes.size}" }
                    val magic = String(bytes, 0, 4, Charsets.US_ASCII)
                    require(magic == "LBJT" || magic == "LBJM") {
                        "表文件缺少 LBJT/LBJM 标记"
                    }
                    flashRegion(
                        l, bytes, listOf(0x162000 to 0x1000, 0x163000 to 0x1000),
                        { p -> progress = p }, "车型车次表"
                    )
                }
                else -> "已取消"
            }
        }
    }
}

/** Erase + write + CRC one image into the matching region. */
private fun flashRegion(
    link: RadioToolLink,
    image: ByteArray,
    regions: List<Pair<Int, Int>>,
    onProgress: (Float) -> Unit,
    what: String
): String {
    /* The smallest region that fits: an 8x8 font (65,424 B) also fits the
     * 16x16 area, but it belongs at its own base. */
    val (base, _) = regions.filter { image.size <= it.second }
        .minByOrNull { it.second }
        ?: throw IllegalStateException("文件 ${image.size} 字节，超出可写区域")
    val sectors = (image.size + 0xFFF) / 0x1000
    for (i in 0 until sectors) {
        val addr = base + i * 0x1000
        link.eraseFlashSector(addr)
        val sector = ByteArray(0x1000) { 0xFF.toByte() }
        val from = i * 0x1000
        val to = minOf(image.size, from + 0x1000)
        image.copyInto(sector, 0, from, to)
        link.writeFlash(addr, sector)
        val crc = link.flashCrc32(addr, 0x1000)
        val expect = crc32Of(sector, 0, 0x1000)
        if (crc != expect) throw IllegalStateException(
            "第 ${i + 1} 扇区校验失败（0x%08X ≠ 0x%08X）".format(crc, expect)
        )
        onProgress((i + 1).toFloat() / sectors)
    }
    return "$what 写入完成（$sectors 个扇区，已 CRC 校验）"
}

private fun crc32Of(data: ByteArray, offset: Int, length: Int): Long {
    val crc = java.util.zip.CRC32()
    val n = minOf(length, data.size - offset)
    if (n > 0) crc.update(data, offset, n)
    return crc.value
}

/* --------------------------- firmware flash ----------------------------- */

private val PACKED_XOR = intArrayOf(
    0x47, 0x22, 0xc0, 0x52, 0x5d, 0x57, 0x48, 0x94, 0xb1, 0x60, 0x60, 0xdb,
    0x6f, 0xe3, 0x4c, 0x7c, 0xd8, 0x4a, 0xd6, 0x8b, 0x30, 0xec, 0x25, 0xe0,
    0x4c, 0xd9, 0x00, 0x7f, 0xbf, 0xe3, 0x54, 0x05, 0xe9, 0x3a, 0x97, 0x6b,
    0xb0, 0x6e, 0x0c, 0xfb, 0xb1, 0x1a, 0xe2, 0xc9, 0xc1, 0x56, 0x47, 0xe9,
    0xba, 0xf1, 0x42, 0xb6, 0x67, 0x5f, 0x0f, 0x96, 0xf7, 0xc9, 0x3c, 0x84,
    0x1b, 0x26, 0xe1, 0x4e, 0x3b, 0x6f, 0x66, 0xe6, 0xa0, 0x6a, 0xb0, 0xbf,
    0xc6, 0xa5, 0x70, 0x3a, 0xba, 0x18, 0x9e, 0x27, 0x1a, 0x53, 0x5b, 0x71,
    0xb1, 0x94, 0x1e, 0x18, 0xf2, 0xd6, 0x81, 0x02, 0x22, 0xfd, 0x5a, 0x28,
    0x91, 0xdb, 0xba, 0x5d, 0x64, 0xc6, 0xfe, 0x86, 0x83, 0x9c, 0x50, 0x1c,
    0x73, 0x03, 0x11, 0xd6, 0xaf, 0x30, 0xf4, 0x2c, 0x77, 0xb2, 0x7d, 0xbb,
    0x3f, 0x29, 0x28, 0x57, 0x22, 0xd6, 0x92, 0x8b
)

private class FwImage(val image: ByteArray, val versionBlock: ByteArray)

/** A .packed.bin has 128-byte XOR obfuscation and a 16-byte version block at
 *  0x2000; a raw bin starts with a plausible SP/reset vector instead. */
private fun unpackIfPacked(bytes: ByteArray): FwImage? {
    if (bytes.size < 0x2020) return null
    val body = bytes.copyOf(bytes.size - 2)
    val decoded = ByteArray(body.size) {
        ((body[it].toInt() and 0xFF) xor PACKED_XOR[it % 128]).toByte()
    }
    val sp = ChannelModel.le32(decoded, 0)
    val reset = ChannelModel.le32(decoded, 4)
    val packed = (sp and 0xFFFF0000.toInt()) == 0x20000000.toInt() &&
        (reset and 0xFF000000.toInt()) == 0x08000000.toInt()
    if (!packed) return null
    val version = decoded.copyOfRange(0x2000, 0x2010)
    val image = ByteArray(decoded.size - 16)
    decoded.copyInto(image, 0, 0, 0x2000)
    decoded.copyInto(image, 0x2000, 0x2010, decoded.size)
    return FwImage(image, version)
}

private fun looksPacked(bytes: ByteArray): Boolean {
    if (bytes.size < 0x2020) return false
    val sp = ChannelModel.le32(bytes, 0)
    val reset = ChannelModel.le32(bytes, 4)
    return !((sp and 0xFFFF0000.toInt()) == 0x20000000.toInt() &&
        (reset and 0xFF000000.toInt()) == 0x08000000.toInt())
}

private fun crc16x(data: ByteArray): Int {
    var crc = 0
    for (b in data) {
        crc = crc xor ((b.toInt() and 0xFF) shl 8)
        repeat(8) {
            crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF
            else (crc shl 1) and 0xFFFF
        }
    }
    return crc
}

private suspend fun flashFirmwareInBootloader(
    context: Context,
    tool: ToolTarget,
    fileBytes: ByteArray,
    onProgress: (Float) -> Unit,
    onMessage: (String) -> Unit,
    link: RadioToolLink,
    onBleBootloader: () -> Unit
): String {
    val model = tool.model
    val fw = unpackIfPacked(fileBytes)
    val image = fw?.image ?: fileBytes
    require(image.size >= 0x1000) { "固件文件太小" }
    if (model != "v1" && fw == null && looksPacked(fileBytes)) {
        throw IllegalStateException("这个文件看起来是 .packed.bin，请先用网页版解包成裸 bin")
    }
    if (model == "v1" && image.size > 0xF000) {
        throw IllegalStateException("V1 固件上限 60 KiB（0xF000）")
    }

    /* target.ble is non-null only when the live link is the K-head BLE bridge,
     * so it decides the path even if this is the first action on the page
     * (no normal-mode handshake happened yet). */
    val bridge = tool.ble
    var bootAnnounce: UvVcpProtocol.Frame? = null
    if (bridge != null) {
        /* K-head BLE bridge: the adapter keeps its own link across the radio's
         * reboot, so the bootloader's 0x0518 announcement arrives on the same
         * GATT notifications.  Not every bootloader drives the K-head UART;
         * listen first and abort before writing a single page if it stays
         * silent. */
        link.close()
        tool.onPrepare()
        delay(300)
        onBleBootloader()
        onMessage("请关机，按住 PTT 再开机（保持蓝牙适配器连接）…")
        link.openRawBle(bridge)
        val until = System.currentTimeMillis() + 60_000
        while (bootAnnounce == null && System.currentTimeMillis() < until) {
            bootAnnounce = link.await(0x0518, 1000)
            if (bootAnnounce == null) {
                onMessage("等待 bootloader 公告…（关机后按住 PTT 再开机，蓝牙保持连接）")
            }
        }
        if (bootAnnounce == null) {
            throw IllegalStateException(
                "蓝牙没有收到 bootloader 公告（0x0518）：这个 bootloader 可能只在 USB 上应答，请改用 USB 刷机"
            )
        }
        onMessage("已收到 bootloader 公告，开始握手…")
    } else {
        link.close()
        tool.onPrepare()
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

        /* The radio reboots into the vendor bootloader: wait for the current
         * device to disappear, then for the bootloader to enumerate. */
        onMessage("请关机后按住 PTT 开机，然后重新插上 USB…")
        val gone = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < gone) {
            val still = manager.deviceList.values.any { it.deviceId == tool.device?.deviceId }
            if (!still) break
            delay(400)
        }
        var boot: UsbDevice? = null
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            boot = manager.deviceList.values.firstOrNull { d ->
                manager.hasPermission(d) && (d.vendorId == 0x36B7 ||
                    (d.interfaceCount > 0 &&
                        d.getInterface(0).interfaceClass == android.hardware.usb.UsbConstants.USB_CLASS_COMM))
            }
            if (boot != null) break
            onMessage("等待 bootloader…（按住 PTT 开机后插 USB）")
            delay(700)
        }
        val bootDevice = boot ?: throw IllegalStateException(
            "没有找到 bootloader：请先关机，按住 PTT 再开机，然后插 USB"
        )
        onMessage("已找到 bootloader，开始握手…")
        link.openRaw(bootDevice)
        bootAnnounce = link.await(0x0518, 6000)
            ?: throw IllegalStateException("bootloader 没有发 0x0518，请重试")
    }
    val announce = bootAnnounce ?: throw IllegalStateException("bootloader 没有应答")

    if (model == "v1") {
        val version = fw?.versionBlock ?: run {
            val b = ByteArray(16)
            "*.01.23".toByteArray(Charsets.US_ASCII).copyInto(b)
            b
        }
        link.drainFrames()
        link.sendRaw(0x0530, version)
        link.await(0x0518, 1200)
        return programLegacy(link, image, onProgress)
    }

    /* Modern 7.00.07+ bootloader: echo its own version, then page writes. */
    val body = announce.body
    val ver = try {
        UvVcpProtocol.versionOf(body.copyOfRange(16, minOf(body.size, 48)))
    } catch (_: Exception) {
        ""
    }
    if (ver.isNotEmpty() && ver < "7.00.07") {
        throw IllegalStateException("bootloader $ver 太旧，需要 7.00.07 以上")
    }
    val echo = ByteArray(4)
    ver.take(4).toByteArray(Charsets.US_ASCII).copyInto(echo)
    var sent = 0
    while (sent < 3) {
        link.sendRaw(0x0530, echo)
        sent++
        link.await(0x0518, 600)
    }
    return programModern(link, image, onProgress)
}

private fun programModern(
    link: RadioToolLink,
    image: ByteArray,
    onProgress: (Float) -> Unit
): String {
    val pageCount = (image.size + 0xFF) / 0x100
    val ts = (System.currentTimeMillis() and 0xFFFFFFFFL).toInt()
    for (page in 0 until pageCount) {
        val offset = page * 0x100
        val length = minOf(0x100, image.size - offset)
        val payload = ByteArray(268) { 0xFF.toByte() }
        UvVcpProtocol.putU32(payload, 0, ts.toLong() and 0xFFFFFFFFL)
        UvVcpProtocol.putU16(payload, 4, page)
        UvVcpProtocol.putU16(payload, 6, pageCount)
        image.copyInto(payload, 12, offset, offset + length)
        var ok = false
        var attempt = 0
        while (!ok && attempt < 4) {
            link.drainFrames()
            link.sendRaw(0x0519, payload)
            val until = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < until) {
                val f = link.await(0x051A, 1000) ?: continue
                if (f.body.size < 8) continue
                val replyPage = UvVcpProtocol.readU16(f.body, 4)
                val err = UvVcpProtocol.readU16(f.body, 6)
                if (replyPage != page) continue
                if (err != 0) throw IllegalStateException("第 ${page + 1} 页被拒绝（错误 $err）")
                ok = true
                break
            }
            attempt++
        }
        if (!ok) throw IllegalStateException("第 ${page + 1} 页写入超时，请重试")
        onProgress((page + 1).toFloat() / pageCount)
    }
    return "固件写入完成（$pageCount 页），请重新开机确认版本"
}

private fun programLegacy(
    link: RadioToolLink,
    image: ByteArray,
    onProgress: (Float) -> Unit
): String {
    val pageCount = (image.size + 0xFF) / 0x100
    for (page in 0 until pageCount) {
        val offset = page * 0x100
        val length = minOf(0x100, image.size - offset)
        val payload = ByteArray(268)
        payload[0] = 0x8a.toByte()
        payload[1] = 0x8d.toByte()
        payload[2] = 0x9f.toByte()
        payload[3] = 0x1d.toByte()
        payload[4] = ((offset shr 8) and 0xFF).toByte()
        payload[5] = (offset and 0xFF).toByte()
        payload[6] = (((pageCount * 0x100) shr 8) and 0xFF).toByte()
        payload[7] = 0
        payload[8] = (length and 0xFF).toByte()
        payload[9] = ((length shr 8) and 0xFF).toByte()
        image.copyInto(payload, 12, offset, offset + length)
        val addressHigh = payload[4]
        var ok = false
        var attempt = 0
        while (!ok && attempt <= 3) {
            link.drainFrames()
            link.sendRaw(0x0519, payload)
            val until = System.currentTimeMillis() + 2000
            while (System.currentTimeMillis() < until) {
                val f = link.await(0x051A, 1000) ?: continue
                if (f.body.size >= 5 && f.body[4] == addressHigh) {
                    ok = true
                    break
                }
            }
            attempt++
        }
        if (!ok) throw IllegalStateException("第 ${page + 1} 页没有确认，请重试")
        onProgress((page + 1).toFloat() / pageCount)
    }
    return "固件写入完成（$pageCount 页），请重新开机确认版本"
}

/* ---------------------------- radio settings ---------------------------- */

@Composable
internal fun RadioSettingsScreen(target: ToolTarget) {
    val model = target.model
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = remember { RadioToolLink(context) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf("") }
    var mem by remember { mutableStateOf<RsMem?>(null) }
    var items by remember { mutableStateOf<List<RsItem>>(emptyList()) }
    var values by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var dirty by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editing by remember { mutableStateOf<RsItem?>(null) }
    var bleUsed by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            link.close()
            if (bleUsed) target.onFinished(true)
        }
    }

    fun reload(l: RadioToolLink) {
        val edition = if (l.version.uppercase().startsWith("LBJRADIO")) "lbj" else "fusion"
        val m = RsMem()
        for ((base, size) in RsData.partsFor(model)) {
            m.add(base, l.readEeprom(base, size))
        }
        val list = RsData.items(model, edition)
        mem = m
        items = list
        values = list.associate { it.id to it.getter(m) }
        dirty = emptySet()
        message = "已读取 ${list.size} 项设置，改完点“写入电台”"
    }

    fun run(block: (RadioToolLink) -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val l: RadioToolLink = if (link.isOpen) link else {
                    withContext(Dispatchers.IO) { openToolLink(link, target) }
                    if (link.isBle) bleUsed = true
                    link
                }
                info = "已连接：${link.version}（${familyTitle(link.firmwareFamily)}）· ${link.transportLabel}"
                withContext(Dispatchers.IO) { block(l) }
            } catch (e: Exception) {
                error = e.message ?: "操作失败"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().background(Color.White).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = { run { reload(it) } }, enabled = !busy) {
                Text(if (mem == null) "读取电台设置" else "重新读取")
            }
            Button(
                onClick = {
                    run { l ->
                        val m = mem ?: return@run
                        for (part in m.dirtyParts()) {
                            l.writeEeprom(part.base, part.bytes)
                        }
                        m.clearDirty()
                        dirty = emptySet()
                        message = "已写入，重启电台后生效"
                    }
                },
                enabled = !busy && dirty.isNotEmpty()
            ) { Text("写入电台") }
        }
        target.blockedReason?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = Color(0xFFC62828),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
        ToolStatus(busy, null, message, error)
        if (info.isNotEmpty()) {
            Text(
                info,
                fontSize = 12.sp,
                color = Color(0xFF2E7D32),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            )
        }
        val m = mem
        if (m == null) {
            Text(
                "先读取电台设置。写入前会自动以只写脏数据的方式保存，重启后生效。",
                fontSize = 12.sp,
                color = Color(TOOL_MUTED),
                modifier = Modifier.padding(14.dp)
            )
            return@Column
        }
        val groups = items.groupBy { it.group }
        LazyColumn(Modifier.fillMaxSize()) {
            for ((group, list) in groups) {
                item(key = "g-$group") {
                    Text(
                        RsData.GROUP_TITLES[group] ?: group,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(TOOL_BLUE),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFF4F7FB))
                            .padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
                items(list, key = { it.id }) { item ->
                    val value = values[item.id] ?: item.getter(m)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { editing = item }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.label,
                                fontSize = 14.sp,
                                fontWeight = if (item.id in dirty) FontWeight.SemiBold
                                else FontWeight.Normal
                            )
                            if (item.note.isNotEmpty()) {
                                Text(item.note, fontSize = 11.sp, color = Color(TOOL_MUTED))
                            }
                        }
                        Text(
                            item.labelFor(value),
                            fontSize = 13.sp,
                            color = if (item.id in dirty) Color(TOOL_BLUE)
                            else MaterialTheme.colorScheme.outline
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(TOOL_BORDER)))
                }
            }
        }
    }

    val item = editing
    if (item != null && mem != null) {
        RsValueDialog(
            item = item,
            current = values[item.id] ?: item.getter(mem!!),
            onDismiss = { editing = null },
            onPick = { v ->
                val m = mem ?: return@RsValueDialog
                item.setter(m, v)
                values = values + (item.id to item.getter(m))
                dirty = dirty + item.id
                editing = null
            }
        )
    }
}

@Composable
private fun RsValueDialog(
    item: RsItem,
    current: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    val options = item.options
    if (options != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(item.label) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(options, key = { it.first }) { (v, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(v) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                label,
                                fontSize = 14.sp,
                                fontWeight = if (v == current) FontWeight.SemiBold
                                else FontWeight.Normal,
                                color = if (v == current) Color(TOOL_BLUE)
                                else Color.Unspecified
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        )
        return
    }
    var text by remember(item.id) { mutableStateOf(current.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.label) },
        text = {
            Column {
                if (item.note.isNotEmpty()) {
                    Text(item.note, fontSize = 12.sp, color = Color(TOOL_MUTED))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isDigit() || c == '-' } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                text.toIntOrNull()?.let { onPick(it) } ?: onDismiss()
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/* ---------------------------- channel editor ---------------------------- */

@Composable
internal fun ChannelEditorScreen(target: ToolTarget) {
    val model = target.model
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = remember { RadioToolLink(context) }
    val chanModel = remember(model) { ChannelModel(model == "v1") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<RadioChannel>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<RadioChannel?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var bleUsed by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            link.close()
            if (bleUsed) target.onFinished(true)
        }
    }

    fun read(l: RadioToolLink) {
        val count = chanModel.count
        val list = ArrayList<RadioChannel>()
        val rs = chanModel.recordSize
        val nb = chanModel.nameBlock
        val asz = chanModel.attrSize
        if (count <= 128) {
            val attrs = l.readEeprom(chanModel.attrBase, count * asz)
            val recs = l.readEeprom(chanModel.recordBase, count * rs)
            val names = l.readEeprom(chanModel.nameBase, count * nb)
            for (i in 0 until count) {
                val attr = attrs.copyOfRange(i * asz, (i + 1) * asz)
                if ((if (asz == 1) attr[0].toInt() and 7
                        else (attr[0].toInt() and 0xFF) or ((attr[1].toInt() and 0xFF) shl 8)) > 6) continue
                list.add(
                    chanModel.parse(
                        i,
                        recs.copyOfRange(i * rs, (i + 1) * rs),
                        names.copyOfRange(i * nb, (i + 1) * nb),
                        attr
                    )
                )
            }
        } else {
            /* Attribute bytes first (2 KB for 1024 channels), then only the
             * programmed slots need a record + name read. */
            val attrs = l.readEeprom(chanModel.attrBase, count * asz)
            for (i in 0 until count) {
                val attr = attrs.copyOfRange(i * asz, (i + 1) * asz)
                val band = if (asz == 1) {
                    attr[0].toInt() and 7
                } else {
                    ((attr[0].toInt() and 0xFF) or ((attr[1].toInt() and 0xFF) shl 8)) and 7
                }
                if (band > 6) continue
                val ch = chanModel.parse(
                    i,
                    l.readEeprom(chanModel.recordBase + i * rs, rs),
                    l.readEeprom(chanModel.nameBase + i * nb, nb),
                    attr
                )
                if (chanModel.isValid(ch)) list.add(ch)
                if (list.size % 16 == 0) message = "读取中… ${i + 1}/$count"
            }
        }
        channels = list
        loaded = true
        message = "已读取 ${list.size} 个信道"
    }

    fun run(block: (RadioToolLink) -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val l: RadioToolLink = if (link.isOpen) link else {
                    withContext(Dispatchers.IO) { openToolLink(link, target) }
                    if (link.isBle) bleUsed = true
                    link
                }
                info = "已连接：${link.version}（${familyTitle(link.firmwareFamily)}）· ${link.transportLabel}"
                withContext(Dispatchers.IO) { block(l) }
            } catch (e: Exception) {
                error = e.message ?: "操作失败"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().background(Color.White).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = { run { read(it) } }, enabled = !busy) {
                Text(if (loaded) "重新读取" else "读取信道")
            }
            Button(
                onClick = {
                    run { l ->
                        var n = 0
                        for (ch in channels) {
                            if (!ch.modified) continue
                            val rec = if (ch.deleted) {
                                ByteArray(chanModel.recordSize) { 0xFF.toByte() }
                            } else {
                                chanModel.buildRecord(ch)
                            }
                            val name = if (ch.deleted) ByteArray(chanModel.nameBlock)
                            else chanModel.encodeName(ch.name)
                            val group = if (chanModel.attrSize == 1) ch.num and 7.inv()
                            else (ch.num and 3.inv()) * 2
                            val attrBase = chanModel.attrBase + group
                            val old = l.readEeprom(attrBase, 8)
                            val attr = old.copyOf()
                            if (chanModel.attrSize == 1) {
                                val oldValue = old[ch.num and 7].toInt() and 0xFF
                                attr[ch.num and 7] = (
                                    if (ch.deleted) 0x07
                                    else chanModel.buildAttr(ch, oldValue)
                                    ).toByte()
                            } else {
                                val off = (ch.num - (ch.num and 3.inv())) * 2
                                val oldValue = (old[off].toInt() and 0xFF) or
                                    ((old[off + 1].toInt() and 0xFF) shl 8)
                                val w = if (ch.deleted) 0x0007
                                else chanModel.buildAttr(ch, oldValue)
                                attr[off] = (w and 0xFF).toByte()
                                attr[off + 1] = ((w shr 8) and 0xFF).toByte()
                            }
                            l.writeEeprom(
                                chanModel.recordBase + ch.num * chanModel.recordSize,
                                rec
                            )
                            l.writeEeprom(
                                chanModel.nameBase + ch.num * chanModel.nameBlock,
                                name
                            )
                            l.writeEeprom(attrBase, attr)
                            ch.modified = false
                            n++
                            message = "写入中… $n"
                        }
                        message = "已写入 $n 个信道，重启电台后生效"
                    }
                },
                enabled = !busy && channels.any { it.modified }
            ) { Text("写入改动") }
        }
        target.blockedReason?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = Color(0xFFC62828),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
        ToolStatus(busy, null, message, error)
        if (info.isNotEmpty()) {
            Text(
                info,
                fontSize = 12.sp,
                color = Color(0xFF2E7D32),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            )
        }
        if (!loaded) {
            Text(
                "读取后可以改频率、名称、功率等；只写改过的信道，重启后生效。",
                fontSize = 12.sp,
                color = Color(TOOL_MUTED),
                modifier = Modifier.padding(14.dp)
            )
            return@Column
        }
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            singleLine = true,
            placeholder = { Text("按频率或名称筛选", fontSize = 13.sp) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        )
        val shown = channels.filter {
            filter.isBlank() ||
                ChannelModel.formatFrequency(it.rxFreq).contains(filter) ||
                it.name.contains(filter, ignoreCase = true)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.num }) { ch ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { editing = ch }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "M${ch.num + 1}",
                        Modifier.width(58.dp),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(TOOL_MUTED)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            ChannelModel.formatFrequency(ch.rxFreq) + " MHz",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            listOfNotNull(
                                ch.name.takeIf { it.isNotEmpty() },
                                chanModel.directions.getOrNull(ch.direction),
                                chanModel.powerNames.getOrNull(ch.outputPower),
                                chanModel.modulations.firstOrNull { it.first == ch.modulation }?.second
                            ).joinToString(" · "),
                            fontSize = 11.sp,
                            color = Color(TOOL_MUTED),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (ch.modified) {
                        Text("改", fontSize = 11.sp, color = Color(TOOL_BLUE))
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(TOOL_BORDER)))
            }
        }
    }

    val ch = editing
    if (ch != null) {
        ChannelEditDialog(
            channel = ch,
            model = chanModel,
            onDismiss = { editing = null },
            onSave = {
                ch.modified = true
                editing = null
                channels = channels.toList()
            }
        )
    }
}

@Composable
private fun ChannelEditDialog(
    channel: RadioChannel,
    model: ChannelModel,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    var rx by remember { mutableStateOf(ChannelModel.formatFrequency(channel.rxFreq)) }
    var offset by remember { mutableStateOf(ChannelModel.formatFrequency(channel.txOffset)) }
    var name by remember(channel.num) { mutableStateOf(channel.name) }
    var power by remember { mutableStateOf(channel.outputPower) }
    var mod by remember { mutableStateOf(channel.modulation) }
    var dir by remember { mutableStateOf(channel.direction) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("M${channel.num + 1}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = rx,
                    onValueChange = { rx = it },
                    singleLine = true,
                    label = { Text("接收频率 MHz") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(8) },
                    singleLine = true,
                    label = { Text("名称（GBK/ASCII，最多 5 汉字）") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((i, d) in model.directions.withIndex()) {
                        TextButton(onClick = { dir = i }) {
                            Text(
                                d,
                                fontWeight = if (dir == i) FontWeight.Bold else FontWeight.Normal,
                                color = if (dir == i) Color(TOOL_BLUE) else Color.Unspecified
                            )
                        }
                    }
                }
                if (dir != 0) {
                    OutlinedTextField(
                        value = offset,
                        onValueChange = { offset = it },
                        singleLine = true,
                        label = { Text("差频 MHz") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text("发射功率", fontSize = 12.sp, color = Color(TOOL_MUTED))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0..6) {
                        TextButton(onClick = { power = i }) {
                            Text(
                                model.powerNames.getOrElse(i) { "$i" },
                                fontSize = 11.sp,
                                fontWeight = if (power == i) FontWeight.Bold
                                else FontWeight.Normal,
                                color = if (power == i) Color(TOOL_BLUE) else Color.Unspecified
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("调制", fontSize = 12.sp, color = Color(TOOL_MUTED))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((v, label) in model.modulations) {
                        TextButton(onClick = { mod = v }) {
                            Text(
                                label,
                                fontSize = 11.sp,
                                fontWeight = if (mod == v) FontWeight.Bold else FontWeight.Normal,
                                color = if (mod == v) Color(TOOL_BLUE) else Color.Unspecified
                            )
                        }
                    }
                }
                if (error != null) {
                    Text(error!!, fontSize = 12.sp, color = Color(0xFFC62828))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val rxHz = ChannelModel.parseFrequency(rx)
                if (rxHz == null) {
                    error = "频率应在 1.8–1300 MHz 之间"
                    return@TextButton
                }
                val offHz = if (dir == 0) 0
                else ChannelModel.parseFrequency(offset) ?: 0
                channel.rxFreq = rxHz
                channel.txOffset = offHz
                channel.direction = dir
                channel.name = name
                channel.outputPower = power
                channel.modulation = mod
                onSave()
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    channel.deleted = true
                    onSave()
                }) { Text("清空", color = Color(0xFFC62828)) }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}
