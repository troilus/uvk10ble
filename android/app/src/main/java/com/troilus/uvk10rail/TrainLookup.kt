package com.troilus.uvk10rail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/*
 * 时刻/经由信息 — the cr.xanyi.eu.org lookup pages inside the companion app.
 *
 * Everything is answered from the trains.db that the 设置 page downloads
 * (routes.js + meta.js); no network is touched here.  Three modes:
 *   车次  substring on the train number, tap opens the full timetable
 *   车站  substring on the station name, tap lists every train calling there
 *   线路  substring on the line name, tap lists the trains running over it
 *
 * The station/line lists come from the stop_index / line_index tables that
 * TrainRepository.buildIndexes() fills at update time (or lazily once after
 * the schema upgrade).
 */

private const val LOOKUP_BLUE = 0xFF1565C0
private const val LOOKUP_BORDER = 0xFFE3EAF3
private const val LOOKUP_MUTED = 0xFF546E7A

@Composable
internal fun TrainLookupScreen(
    trainRepo: TrainRepository,
    status: TrainDataStatus,
    onUpdate: () -> Unit
) {
    /* Page stack: the list first, then at most one of train/station/line.
     * Opening a train from a station keeps the station, so back returns there. */
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var trainNo by rememberSaveable { mutableStateOf("") }
    var stationIdx by rememberSaveable { mutableIntStateOf(-1) }
    var stationName by rememberSaveable { mutableStateOf("") }
    var lineIdx by rememberSaveable { mutableIntStateOf(-1) }
    var lineName by rememberSaveable { mutableStateOf("") }

    val hasData = status.version.isNotEmpty()

    when {
        trainNo.isNotEmpty() -> TrainLookupTrainPage(
            trainRepo = trainRepo,
            no = trainNo,
            onBack = { trainNo = "" }
        )
        stationIdx >= 0 -> TrainLookupStationPage(
            trainRepo = trainRepo,
            idx = stationIdx,
            name = stationName,
            onBack = { stationIdx = -1; stationName = "" },
            onOpenTrain = { trainNo = it }
        )
        lineIdx >= 0 -> TrainLookupLinePage(
            trainRepo = trainRepo,
            idx = lineIdx,
            name = lineName,
            onBack = { lineIdx = -1; lineName = "" },
            onOpenTrain = { trainNo = it }
        )
        else -> TrainLookupSearchPage(
            trainRepo = trainRepo,
            hasData = hasData,
            status = status,
            mode = mode,
            query = query,
            onMode = { mode = it },
            onQuery = { query = it },
            onUpdate = onUpdate,
            onOpenTrain = { trainNo = it },
            onOpenStation = { idx, name -> stationIdx = idx; stationName = name },
            onOpenLine = { idx, name -> lineIdx = idx; lineName = name }
        )
    }
}

@Composable
private fun TrainLookupSearchPage(
    trainRepo: TrainRepository,
    hasData: Boolean,
    status: TrainDataStatus,
    mode: Int,
    query: String,
    onMode: (Int) -> Unit,
    onQuery: (String) -> Unit,
    onUpdate: () -> Unit,
    onOpenTrain: (String) -> Unit,
    onOpenStation: (Int, String) -> Unit,
    onOpenLine: (Int, String) -> Unit
) {
    var trains by remember { mutableStateOf<List<TrainSummary>>(emptyList()) }
    var stations by remember { mutableStateOf<List<StationSummary>>(emptyList()) }
    var lines by remember { mutableStateOf<List<LineSummary>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(mode, query, hasData) {
        if (!hasData) return@LaunchedEffect
        if (query.isBlank()) {
            trains = emptyList()
            stations = emptyList()
            lines = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(220)
        when (mode) {
            1 -> {
                stations = trainRepo.searchStations(query)
                lines = emptyList()
                trains = emptyList()
            }
            2 -> {
                lines = trainRepo.searchLines(query)
                stations = emptyList()
                trains = emptyList()
            }
            else -> {
                trains = trainRepo.searchTrains(query)
                stations = emptyList()
                lines = emptyList()
            }
        }
        searching = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxWidth().background(Color.White).padding(12.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                placeholder = {
                    Text(
                        when (mode) {
                            1 -> "输入车站名，如 北京"
                            2 -> "输入线路名，如 京沪"
                            else -> "输入车次，如 V996"
                        },
                        fontSize = 14.sp
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LookupModeChip("车次", mode == 0) { onMode(0) }
                LookupModeChip("车站", mode == 1) { onMode(1) }
                LookupModeChip("线路", mode == 2) { onMode(2) }
            }
        }

        if (!hasData) {
            LookupHintCard(
                title = "还没有时刻/经由数据",
                body = "先在“设置 → 车次/经由数据”更新一次，更新完就能在这里查车次、车站和线路。",
                action = "去更新",
                onAction = onUpdate
            )
            return@Column
        }

        if (searching) {
            Box(Modifier.fillMaxWidth().padding(top = 24.dp), Alignment.Center) {
                CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
            }
            return@Column
        }

        if (query.isBlank()) {
            LookupHintCard(
                title = "查车次／车站／线路",
                body = "数据版本 ${status.version}" +
                    (if (status.trainCount > 0) " · ${status.trainCount} 趟车" else "") +
                    "。输入关键字即可检索，不需要联网。",
                action = null,
                onAction = null
            )
            return@Column
        }

        when (mode) {
            1 -> LookupResultList(
                empty = stations.isEmpty(),
                emptyText = "没有匹配的车站"
            ) {
                items(stations, key = { "s${it.idx}" }) { s ->
                    LookupRow(
                        title = s.name,
                        trailing = "${s.trains} 趟",
                        detail = null
                    ) { onOpenStation(s.idx, s.name) }
                }
            }
            2 -> LookupResultList(
                empty = lines.isEmpty(),
                emptyText = "没有匹配的线路"
            ) {
                items(lines, key = { "l${it.idx}" }) { l ->
                    LookupRow(
                        title = l.name,
                        trailing = "${l.trains} 趟",
                        detail = "${l.stations} 站 · ${l.km} km"
                    ) { onOpenLine(l.idx, l.name) }
                }
            }
            else -> LookupResultList(
                empty = trains.isEmpty(),
                emptyText = "没有匹配的车次"
            ) {
                items(trains, key = { "t${it.no}" }) { t ->
                    LookupRow(
                        title = if (t.label.isNotEmpty() && t.label != t.no) t.label else t.no,
                        trailing = null,
                        detail = listOfNotNull(
                            t.from.takeIf { it.isNotEmpty() && it != "?" }?.let {
                                "$it → ${t.to}"
                            },
                            t.no.takeIf { it != t.label }
                        ).joinToString(" · ")
                    ) { onOpenTrain(t.no) }
                }
            }
        }
    }
}

@Composable
private fun LookupResultList(
    empty: Boolean,
    emptyText: String,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit
) {
    if (empty) {
        Box(Modifier.fillMaxWidth().padding(top = 32.dp), Alignment.Center) {
            Text(emptyText, fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        content()
    }
}

@Composable
private fun LookupRow(
    title: String,
    trailing: String?,
    detail: String?,
    onClick: () -> Unit
) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.weight(1f))
            if (trailing != null) {
                Text(trailing, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            }
        }
        if (detail != null) {
            Text(
                detail,
                fontSize = 11.sp,
                color = Color(LOOKUP_MUTED),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp).padding(bottom = 8.dp)
            )
        }
        Box(
            Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER))
        )
    }
}

@Composable
private fun LookupModeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) Color(0xFFE3F2FD) else Color.White,
        border = BorderStroke(
            1.dp,
            if (selected) Color(LOOKUP_BLUE) else Color(LOOKUP_BORDER)
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color(LOOKUP_BLUE) else Color(LOOKUP_MUTED)
        )
    }
}

@Composable
private fun LookupHintCard(
    title: String,
    body: String,
    action: String?,
    onAction: (() -> Unit)?
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(LOOKUP_BORDER)),
        modifier = Modifier.fillMaxWidth().padding(12.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(body, fontSize = 12.sp, color = Color(LOOKUP_MUTED))
            if (action != null && onAction != null) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun LookupPageHeader(
    title: String,
    subtitle: String?,
    onBack: () -> Unit
) {
    Column(Modifier.fillMaxWidth().background(Color.White)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color(LOOKUP_BLUE)
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(LOOKUP_BLUE),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER)))
    }
}

@Composable
private fun TrainLookupTrainPage(
    trainRepo: TrainRepository,
    no: String,
    onBack: () -> Unit
) {
    var info by remember(no) { mutableStateOf<TrainInfo?>(null) }
    var loading by remember(no) { mutableStateOf(true) }
    LaunchedEffect(no) {
        loading = true
        info = trainRepo.byNumber(no)
        loading = false
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LookupPageHeader(
            title = info?.pair?.label?.takeIf { it.isNotEmpty() } ?: no,
            subtitle = info?.let { "${it.from} → ${it.to} · 全程 ${it.totalKm} km" },
            onBack = onBack
        )
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(top = 28.dp), Alignment.Center) {
                CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
            }
            return@Column
        }
        val detail = info
        if (detail == null) {
            LookupHintCard(
                title = "没有这趟车",
                body = "数据里没有 $no 的路线，可能是车次号写错，或者数据需要更新。",
                action = null,
                onAction = null
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(LOOKUP_BORDER))
            ) {
                Column(Modifier.padding(12.dp)) {
                    /* No card here, so there is no "current km" to highlight. */
                    TrainDetailSection(detail, -1)
                }
            }
        }
    }
}

@Composable
private fun TrainLookupStationPage(
    trainRepo: TrainRepository,
    idx: Int,
    name: String,
    onBack: () -> Unit,
    onOpenTrain: (String) -> Unit
) {
    var rows by remember(idx) { mutableStateOf<List<StationTrain>>(emptyList()) }
    var loading by remember(idx) { mutableStateOf(true) }
    LaunchedEffect(idx) {
        loading = true
        rows = trainRepo.stationTrains(idx)
        loading = false
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LookupPageHeader(
            title = name,
            subtitle = if (loading) "读取中…" else "${rows.size} 趟车经过本站",
            onBack = onBack
        )
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(top = 28.dp), Alignment.Center) {
                CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
            }
            return@Column
        }
        if (rows.isEmpty()) {
            LookupHintCard(
                title = "没有经过本站的车次",
                body = "车站索引里没有 $name 的记录，可能这版数据还没有收录。",
                action = null,
                onAction = null
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows, key = { "${it.no}-${it.km}" }) { r ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenTrain(r.no) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (r.label.isNotEmpty()) r.label else r.no,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${r.from} → ${r.to}",
                            fontSize = 11.sp,
                            color = Color(LOOKUP_MUTED),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "${fmtTrainMin(r.arr)} / ${fmtTrainMin(r.dep)}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            "${r.km} km",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER)))
            }
        }
    }
}

@Composable
private fun TrainLookupLinePage(
    trainRepo: TrainRepository,
    idx: Int,
    name: String,
    onBack: () -> Unit,
    onOpenTrain: (String) -> Unit
) {
    var rows by remember(idx) { mutableStateOf<List<LineTrain>>(emptyList()) }
    var loading by remember(idx) { mutableStateOf(true) }
    LaunchedEffect(idx) {
        loading = true
        rows = trainRepo.lineTrains(idx)
        loading = false
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LookupPageHeader(
            title = name,
            subtitle = if (loading) "读取中…" else "${rows.size} 趟车经过这条线路",
            onBack = onBack
        )
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(top = 28.dp), Alignment.Center) {
                CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
            }
            return@Column
        }
        if (rows.isEmpty()) {
            LookupHintCard(
                title = "没有这条线路的车次",
                body = "线路索引里没有 $name 的记录，可能这版数据还没有收录。",
                action = null,
                onAction = null
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows, key = { "${it.no}-${it.km}" }) { r ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenTrain(r.no) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (r.label.isNotEmpty()) r.label else r.no,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${r.from} → ${r.to}",
                            fontSize = 11.sp,
                            color = Color(LOOKUP_MUTED),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        "${r.km}–${r.toKm} km",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.outline,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER)))
            }
        }
    }
}
