package com.troilus.uvk10rail

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as GColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun rarityColor(rarity: String): Color = when (rarity) {
    "rare" -> Color(0xFF1565C0)
    "epic" -> Color(0xFF7B1FA2)
    "legendary" -> Color(0xFFE65100)
    else -> Color(0xFF607D8B)
}

private fun rarityBg(rarity: String): Color = when (rarity) {
    "rare" -> Color(0xFFE3F2FD)
    "epic" -> Color(0xFFF3E5F5)
    "legendary" -> Color(0xFFFFF3E0)
    else -> Color(0xFFECEFF1)
}

private fun fmtTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun fmtDay(ms: Long): String =
    SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ms))

private fun fmtTimeShort(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AchievementScreen(engine: AchievementEngine) {
    val state by engine.state.collectAsState()
    val catalog by engine.catalog.collectAsState()
    val source by engine.catalogSource.collectAsState()
    val profile by engine.profile.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var category by rememberSaveable { mutableStateOf("all") }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var showCollection by rememberSaveable { mutableStateOf(false) }
    var statusFilter by rememberSaveable { mutableStateOf("all") }
    var showNameDialog by remember { mutableStateOf(false) }
    var nameDraft by remember(profile.name) { mutableStateOf(profile.name) }
    var message by remember { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }

    val categories = remember(catalog) { catalog.categories.sortedBy { it.order } }
    val defs = remember(catalog, category, statusFilter, state.unlocks) {
        catalog.achievements.filter { a ->
            if (category != "all" && a.category != category) return@filter false
            val unlocked = state.unlocks.containsKey(a.id)
            when (statusFilter) {
                "unlocked" -> unlocked
                "locked" -> !unlocked
                else -> true
            }
        }
    }
    val unlockedCount = remember(state.unlocks, catalog) {
        catalog.achievements.count { state.unlocks.containsKey(it.id) }
    }
    val totalPoints = remember(state.unlocks, catalog) {
        catalog.achievements.filter { state.unlocks.containsKey(it.id) }.sumOf { it.points }
    }
    val allPoints = remember(catalog) { catalog.achievements.sumOf { it.points } }

    /* Auto refresh (at most every 6 h); failures stay silent in the summary. */
    LaunchedEffect(Unit) {
        val msg = engine.refreshCatalog(force = false)
        if (msg.isNotEmpty()) message = msg
    }

    Column(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SummaryCard(
                    unlocked = unlockedCount,
                    total = catalog.achievements.size,
                    points = totalPoints,
                    allPoints = allPoints,
                    source = source,
                    revision = catalog.revision,
                    updated = catalog.updated,
                    userName = profile.name,
                    refreshing = refreshing,
                    onNameClick = {
                        nameDraft = profile.name
                        showNameDialog = true
                    },
                    message = message,
                    onRefresh = {
                        if (!refreshing) {
                            refreshing = true
                            scope.launch {
                                message = engine.refreshCatalog(force = true)
                                refreshing = false
                            }
                        }
                    }
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showCollection = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("收集明细", fontSize = 12.sp, maxLines = 1) }
                    OutlinedButton(
                        onClick = {
                            AchievementShare.shareSummary(
                                context, catalog, state, engine, unlockedCount, totalPoints,
                                profile.name
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Share, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("分享总览", fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = category == "all",
                        onClick = { category = "all" },
                        label = {
                            Text(
                                "全部 $unlockedCount/${catalog.achievements.size}",
                                fontSize = 12.sp
                            )
                        }
                    )
                    for (c in categories) {
                        val items = catalog.achievements.filter { it.category == c.id }
                        val done = items.count { state.unlocks.containsKey(it.id) }
                        FilterChip(
                            selected = category == c.id,
                            onClick = { category = c.id },
                            label = { Text("${c.name} $done/${items.size}", fontSize = 12.sp) }
                        )
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                var showStatusMenu by remember { mutableStateOf(false) }
                val lockedCount = catalog.achievements.size - unlockedCount
                val label = when (statusFilter) {
                    "unlocked" -> "仅已解锁（$unlockedCount）"
                    "locked" -> "仅未解锁（$lockedCount）"
                    else -> "全部状态（${catalog.achievements.size}）"
                }
                Box {
                    OutlinedButton(
                        onClick = { showStatusMenu = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("筛选：$label", fontSize = 12.sp) }
                    DropdownMenu(
                        expanded = showStatusMenu,
                        onDismissRequest = { showStatusMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("全部状态（${catalog.achievements.size}）") },
                            onClick = { statusFilter = "all"; showStatusMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("仅未解锁（$lockedCount）") },
                            onClick = { statusFilter = "locked"; showStatusMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("仅已解锁（$unlockedCount）") },
                            onClick = { statusFilter = "unlocked"; showStatusMenu = false }
                        )
                    }
                }
            }
            items(defs, key = { it.id }) { def ->
                val unlockedAt = state.unlocks[def.id]
                val pct = engine.collectionPercent(def)
                AchievementCard(
                    def = def,
                    unlockedAt = unlockedAt,
                    hits = engine.hitCount(def.id),
                    progress = engine.progress(def).toFloat(),
                    progressText = engine.progressText(def) +
                        (if (pct != null && unlockedAt == null) " · $pct%" else ""),
                    onClick = { selectedId = def.id }
                )
            }
        }
    }

    val selected = catalog.def(selectedId)
    if (selected != null) {
        val unlockedAt = state.unlocks[selected.id]
        AchievementDetailDialog(
            def = selected,
            categoryName = catalog.categoryName(selected.category),
            unlockedAt = unlockedAt,
            hits = engine.hitCount(selected.id),
            progress = engine.progress(selected).toFloat(),
            progressText = engine.progressText(selected),
            witnesses = engine.witnessesOf(selected.id),
            collection = engine.collectionInfo(selected),
            onShare = {
                AchievementShare.shareAchievement(
                    context, selected, unlockedAt, engine.hitCount(selected.id),
                    unlockedCount, catalog.achievements.size, profile.name,
                    engine.witnessesOf(selected.id)
                )
            },
            onDismiss = { selectedId = "" }
        )
    }

    if (showCollection) {
        CollectionDialog(
            engine = engine,
            onDismiss = { showCollection = false }
        )
    }

    if (showNameDialog) {
        AlertDialog(
            onDismissRequest = { showNameDialog = false },
            title = { Text("设置用户名") },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { if (it.length <= 20) nameDraft = it },
                    singleLine = true,
                    label = { Text("用户名（最多 20 字）") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.setUserName(nameDraft)
                    showNameDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showNameDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SummaryCard(
    unlocked: Int,
    total: Int,
    points: Int,
    allPoints: Int,
    source: String,
    revision: Int,
    updated: String,
    userName: String,
    refreshing: Boolean,
    onNameClick: () -> Unit,
    message: String,
    onRefresh: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE3EAF3))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                "用户：${userName.ifEmpty { "未设置用户名" }}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF1565C0),
                modifier = Modifier.clickable(onClick = onNameClick)
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🏆", fontSize = 34.sp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "已解锁 $unlocked / $total",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1565C0)
                    )
                    Text(
                        "成就点数 $points / $allPoints · 列表 r$revision（$source）" +
                            (if (updated.isNotEmpty()) " · $updated" else ""),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                TextButton(onClick = onRefresh, enabled = !refreshing) {
                    Icon(
                        Icons.Filled.Refresh, null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (refreshing) "刷新中" else "刷新", fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { if (total > 0) unlocked.toFloat() / total else 0f },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = Color(0xFF1565C0),
                trackColor = Color(0xFFE3EAF3)
            )
            if (message.isNotEmpty()) {
                Text(
                    message,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun AchievementCard(
    def: AchievementDef,
    unlockedAt: Long?,
    hits: Int,
    progress: Float,
    progressText: String,
    onClick: () -> Unit
) {
    val unlocked = unlockedAt != null
    val hide = def.hidden && !unlocked
    val accent = rarityColor(def.rarity)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (unlocked) Color.White else Color(0xFFF7F9FC)
        ),
        border = BorderStroke(
            if (unlocked) 1.5.dp else 1.dp,
            if (unlocked) accent.copy(alpha = 0.55f) else Color(0xFFE3EAF3)
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (hide) "❓" else def.icon, fontSize = 26.sp)
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (unlocked) rarityBg(def.rarity) else Color(0xFFECEFF1)
                ) {
                    Text(
                        if (unlocked) def.rarityLabel else if (hide) "隐藏" else def.rarityLabel,
                        fontSize = 10.sp,
                        color = if (unlocked) accent else Color(0xFF78909C),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (hide) "???" else def.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (unlocked) Color(0xFF1A2733) else Color(0xFF546E7A),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                if (hide) "隐藏成就，解锁后揭晓" else def.desc,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp
            )
            Spacer(Modifier.height(8.dp))
            if (unlocked) {
                Text(
                    "已解锁" + (if (hits > 0) " · 达成 $hits 次" else ""),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent
                )
                Text(
                    fmtTime(unlockedAt),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            } else {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = accent,
                    trackColor = Color(0xFFE3EAF3)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (progressText.isNotEmpty()) progressText else "未解锁",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AchievementDetailDialog(
    def: AchievementDef,
    categoryName: String,
    unlockedAt: Long?,
    hits: Int,
    progress: Float,
    progressText: String,
    witnesses: List<Witness>,
    collection: CollectionInfo?,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    val unlocked = unlockedAt != null
    val accent = rarityColor(def.rarity)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (def.hidden && !unlocked) "❓" else def.icon, fontSize = 30.sp)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        if (def.hidden && !unlocked) "???" else def.name,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "$categoryName · ${def.rarityLabel} · ${def.points} 点",
                        fontSize = 11.sp,
                        color = accent
                    )
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    if (def.hidden && !unlocked) "隐藏成就，解锁后揭晓。" else def.desc,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
                Spacer(Modifier.height(12.dp))
                if (unlocked) {
                    Text(
                        "解锁时间：${fmtTime(unlockedAt)}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    if (hits > 0) {
                        Text(
                            "已达成 $hits 次",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = accent,
                        trackColor = Color(0xFFE3EAF3)
                    )
                    Text(
                        if (progressText.isNotEmpty()) "进度：$progressText" else "尚未达成",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                if (collection != null) {
                    Spacer(Modifier.height(14.dp))
                    val pct = (collection.percent * 100).toInt()
                    val got = collection.collected.size
                    val all = got + collection.missing.size
                    Text(
                        "子进度：已收集 $got" + (if (all > 0) " / $all" else "") + "（$pct%）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1565C0)
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { collection.percent.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = Color(0xFF1565C0),
                        trackColor = Color(0xFFE3EAF3)
                    )
                    Spacer(Modifier.height(8.dp))
                    if (collection.collected.isEmpty() && collection.missing.isEmpty()) {
                        Text(
                            "还没有收集到",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    } else {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (it in collection.collected) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFE8F5E9),
                                    border = BorderStroke(1.dp, Color(0xFFC8E6C9))
                                ) {
                                    Text(
                                        it.name + (if (it.count > 1) " ×${it.count}" else "") +
                                            (if (it.firstAt > 0) " · ${fmtDay(it.firstAt)}" else ""),
                                        fontSize = 11.sp,
                                        color = Color(0xFF1B5E20),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            for (m in collection.missing) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFF5F7FA),
                                    border = BorderStroke(1.dp, Color(0xFFE3EAF3))
                                ) {
                                    Text(
                                        m,
                                        fontSize = 11.sp,
                                        color = Color(0xFF90A4AE),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                if (witnesses.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "相关卡片（${witnesses.size}）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1565C0)
                    )
                    Spacer(Modifier.height(4.dp))
                    for (w in witnesses.asReversed()) {
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                fmtTimeShort(w.at) + "  ",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                            Text(
                                w.text,
                                fontSize = 11.sp,
                                color = Color(0xFF33475B),
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = onShare) {
                    Icon(Icons.Filled.Share, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("分享")
                }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionDialog(engine: AchievementEngine, onDismiss: () -> Unit) {
    val state by engine.state.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("收集明细") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                CollectionSection(engine, "车型", "models", "🚆", state)
                Spacer(Modifier.height(12.dp))
                CollectionSection(engine, "线路", "routes", "🗺️", state)
                Spacer(Modifier.height(12.dp))
                CollectionSection(engine, "未匹配线路", "unmatchedRoutes", "❔", state)
                Spacer(Modifier.height(12.dp))
                CollectionSection(engine, "车次类型", "trainTypes", "🔤", state)
                Spacer(Modifier.height(12.dp))
                CollectionSection(engine, "担当局段", "bureaus", "🚩", state)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionSection(
    engine: AchievementEngine,
    title: String,
    kind: String,
    icon: String,
    state: AchievementState
) {
    /* state is read so the chips refresh whenever the engine publishes. */
    val list = remember(state) { engine.tallyList(kind) }
    Text(
        "$icon $title（${list.size}）",
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color(0xFF1565C0)
    )
    Spacer(Modifier.height(6.dp))
    if (list.isEmpty()) {
        Text(
            "还没有收集到",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.outline
        )
    } else {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((name, count) in list) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFF1F5FA),
                    border = BorderStroke(1.dp, Color(0xFFE3EAF3))
                ) {
                    Text(
                        "$name ×$count",
                        fontSize = 12.sp,
                        color = Color(0xFF1A2733),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

/**
 * Draws the share cards with plain Android Canvas (no extra dependency) and
 * sends them through a chooser.  Images go to cacheDir/share and are exposed
 * with the app's FileProvider.
 */
object AchievementShare {

    private fun colors(rarity: String): Pair<Int, Int> = when (rarity) {
        "rare" -> 0xFF0D47A1.toInt() to 0xFF42A5F5.toInt()
        "epic" -> 0xFF4A148C.toInt() to 0xFFAB47BC.toInt()
        "legendary" -> 0xFFBF360C.toInt() to 0xFFFFB74D.toInt()
        else -> 0xFF263238.toInt() to 0xFF78909C.toInt()
    }

    private fun bgPaint(w: Int, h: Int, top: Int, bottom: Int): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(), top, bottom, Shader.TileMode.CLAMP
            )
        }

    private fun textPaint(size: Float, bold: Boolean = false, color: Int = GColor.WHITE): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(
                Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL
            )
        }

    private fun drawWrapped(
        canvas: Canvas,
        text: String,
        paint: Paint,
        centerX: Float,
        top: Float,
        width: Int,
        maxLines: Int
    ) {
        val tp = TextPaint(paint)
        tp.textAlign = Paint.Align.LEFT
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, tp, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(10f, 1f)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(centerX - width / 2f, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawPill(canvas: Canvas, text: String, centerX: Float, top: Float, paint: Paint) {
        val tw = paint.measureText(text)
        val padH = 34f
        val h = 74f
        val rect = RectF(centerX - tw / 2f - padH, top, centerX + tw / 2f + padH, top + h)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
        canvas.drawRoundRect(rect, h / 2f, h / 2f, bg)
        val baseline = top + h / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(text, centerX, baseline, paint)
    }

    private fun saveAndShare(context: Context, bmp: Bitmap, name: String, text: String) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, name)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri: Uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享成就").apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(chooser)
    }

    /** Prefer one LBJ + one TDCS witness, then the most recent others; max 3. */
    private fun relatedWitnesses(list: List<Witness>): List<Witness> {
        if (list.isEmpty()) return emptyList()
        val recent = list.takeLast(8)
        val out = ArrayList<Witness>(3)
        val lbj = recent.lastOrNull { it.text.startsWith("LBJ") }
        val tdcs = recent.lastOrNull { it.text.startsWith("TDCS") }
        if (lbj != null) out.add(lbj)
        if (tdcs != null && tdcs != lbj) out.add(tdcs)
        for (w in recent.asReversed()) {
            if (out.size >= 3) break
            if (!out.contains(w)) out.add(w)
        }
        return out
    }

    fun shareAchievement(
        context: Context,
        def: AchievementDef,
        unlockedAt: Long?,
        hits: Int,
        unlocked: Int,
        total: Int,
        userName: String,
        witnesses: List<Witness>
    ) {
        val related = relatedWitnesses(witnesses)
        val h = if (related.isEmpty()) 1440 else 1620
        val w = 1080
        val unlocked = unlockedAt != null
        val (top, bottom) = colors(if (unlocked) def.rarity else "common")
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint(w, h, top, bottom))
        /* soft decorative circles */
        val deco = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
        c.drawCircle(920f, 180f, 260f, deco)
        c.drawCircle(120f, 1240f, 300f, deco)

        c.drawText("LBJ固件伴侣 · 成就", w / 2f, 120f, textPaint(40f, color = 0xE6FFFFFF.toInt()))
        c.drawText(def.icon, w / 2f, 500f, textPaint(220f))

        val namePaint = textPaint(if (def.name.length > 7) 78f else 96f, bold = true)
        c.drawText(def.name, w / 2f, 690f, namePaint)
        drawPill(
            c,
            "${def.rarityLabel} · ${def.points} 点",
            w / 2f, 730f,
            textPaint(38f, color = 0xFFFFFFFF.toInt())
        )
        drawWrapped(c, def.desc, textPaint(44f), w / 2f, 850f, 880, 4)

        /* related cards (LBJ / TDCS) */
        if (related.isNotEmpty()) {
            c.drawText("相关卡片", w / 2f, 990f, textPaint(34f, color = 0xCCFFFFFF.toInt()))
            var ry = 1040f
            for (r in related) {
                drawWrapped(
                    c,
                    fmtTimeShort(r.at) + "  " + r.text,
                    textPaint(30f, color = 0xE6FFFFFF.toInt()),
                    w / 2f, ry, 900, 2
                )
                ry += 86f
            }
        }

        /* bottom panel */
        val panelTop = h - 320f
        val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        c.drawRoundRect(RectF(80f, panelTop, w - 80f, h - 90f), 36f, 36f, panel)
        if (unlocked) {
            c.drawText(
                "已解锁 · " + fmtTime(unlockedAt!!),
                w / 2f, panelTop + 88f,
                textPaint(40f, bold = true)
            )
            c.drawText(
                if (hits > 1) "已达成 $hits 次" else "已解锁 1 次",
                w / 2f, panelTop + 148f,
                textPaint(34f, color = 0xE6FFFFFF.toInt())
            )
        } else {
            c.drawText("尚未解锁", w / 2f, panelTop + 88f, textPaint(44f, bold = true))
            c.drawText(
                "当前进度：${if (def.rule.repeat != null) "进行中" else "未达成"}",
                w / 2f, panelTop + 148f,
                textPaint(34f, color = 0xE6FFFFFF.toInt())
            )
        }
        c.drawText(
            "已解锁 $unlocked / $total",
            w / 2f, panelTop + 198f,
            textPaint(30f, color = 0xCCFFFFFF.toInt())
        )
        val who = if (userName.isNotEmpty()) userName else "未设置用户名"
        c.drawText(who, w / 2f, h - 56f, textPaint(30f, color = 0xD9FFFFFF.toInt()))
        c.drawText(
            "lbj.xanyi.eu.org/achievements",
            w / 2f, h - 22f,
            textPaint(26f, color = 0xB3FFFFFF.toInt())
        )

        var text = if (unlocked) {
            "我在 LBJ固件伴侣 解锁了成就「${def.name}」：${def.desc}"
        } else {
            "LBJ固件伴侣 成就「${def.name}」：${def.desc}"
        }
        if (related.isNotEmpty()) {
            text += "\n相关卡片：" + related.joinToString("；") { it.text }
        }
        saveAndShare(context, bmp, "achievement_${def.id}.png", text)
    }

    fun shareSummary(
        context: Context,
        catalog: AchievementCatalog,
        state: AchievementState,
        engine: AchievementEngine,
        unlocked: Int,
        points: Int,
        userName: String
    ) {
        val w = 1080
        val h = 2000
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint(w, h, 0xFF0D47A1.toInt(), 0xFF42A5F5.toInt()))
        val deco = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
        c.drawCircle(920f, 180f, 260f, deco)
        c.drawCircle(120f, 1840f, 300f, deco)

        c.drawText("LBJ固件伴侣 · 成就总览", w / 2f, 130f, textPaint(44f, color = 0xE6FFFFFF.toInt()))
        c.drawText("🏆", w / 2f, 340f, textPaint(150f))
        c.drawText("$unlocked / ${catalog.achievements.size}", w / 2f, 500f, textPaint(100f, bold = true))
        c.drawText("已解锁成就 · $points 点", w / 2f, 565f, textPaint(38f, color = 0xE6FFFFFF.toInt()))
        val who = if (userName.isNotEmpty()) userName else "未设置用户名"
        c.drawText(who, w / 2f, 615f, textPaint(32f, color = 0xD9FFFFFF.toInt()))

        val p = if (catalog.achievements.isEmpty()) 0f
        else unlocked.toFloat() / catalog.achievements.size
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GColor.WHITE }
        c.drawRoundRect(RectF(140f, 660f, w - 140f, 692f), 16f, 16f, track)
        c.drawRoundRect(RectF(140f, 660f, 140f + (w - 280f) * p, 692f), 16f, 16f, fill)

        /* collection details: models / routes / train types / bureaus */
        val sections = listOf(
            "车型" to engine.tallyList("models"),
            "线路" to engine.tallyList("routes"),
            "车次类型" to engine.tallyList("trainTypes"),
            "担当局段" to engine.tallyList("bureaus")
        )
        var y = 760f
        for ((title, list) in sections) {
            c.drawText("$title（${list.size}）", w / 2f, y, textPaint(34f, bold = true))
            y += 48f
            val names = if (list.isEmpty()) "还没有收集到"
            else list.take(10).joinToString("、") { it.first } +
                (if (list.size > 10) " 等${list.size}项" else "")
            drawWrapped(
                c, names, textPaint(28f, color = 0xE6FFFFFF.toInt()),
                w / 2f, y, 920, 2
            )
            y += 100f
        }

        /* latest unlocked achievements */
        val recent = catalog.achievements
            .filter { state.unlocks.containsKey(it.id) }
            .sortedByDescending { state.unlocks[it.id] ?: 0L }
            .take(4)
        y += 20f
        if (recent.isEmpty()) {
            c.drawText("还没有解锁成就，快去守听吧！", w / 2f, y, textPaint(36f, color = 0xE6FFFFFF.toInt()))
        } else {
            c.drawText("最近解锁", w / 2f, y, textPaint(32f, color = 0xCCFFFFFF.toInt()))
            y += 66f
            for (d in recent) {
                c.drawText(
                    "${d.icon}  ${d.name}  ·  ${d.rarityLabel}",
                    w / 2f, y,
                    textPaint(36f, bold = true)
                )
                y += 62f
            }
        }
        c.drawText("lbj.xanyi.eu.org/achievements", w / 2f, h - 32f, textPaint(26f, color = 0xB3FFFFFF.toInt()))

        val text = "我在 LBJ固件伴侣 已解锁 $unlocked / ${catalog.achievements.size} 个成就（$points 点）"
        saveAndShare(context, bmp, "achievement_summary.png", text)
    }
}
