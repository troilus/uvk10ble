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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
 * (routes.js + meta.js); no network is touched here.  One search box covers
 * all three kinds and the result list is grouped:
 *   车次  number substring (aliases/number-change codes included)
 *   车站  station-name substring, opens every train calling there
 *   线路  line-name substring, opens the trains running over it
 *
 * The page stack lives in MainActivity (train/station/line), so the top-bar
 * back arrow and the system back key pop one card at a time instead of
 * leaving the whole screen.
 */

private const val LOOKUP_BLUE = 0xFF1565C0
private const val LOOKUP_BORDER = 0xFFE3EAF3
private const val LOOKUP_MUTED = 0xFF546E7A

/** Separators cr accepts between two station names ("成都东 上海" needs none). */
private val PAIR_SEP = Regex("\\s*(?:到|至|→|->|—|－|~|～|-)\\s*")

/**
 * Splits "A B" / "A到B" into two candidate station names.  Whitespace wins
 * so stations whose own name contains 到 / 至 (到保, 东至) are not cut.
 */
internal fun splitPairQuery(raw: String): Pair<String, String>? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val ws = s.split(Regex("[\\s\u3000]+")).filter { it.isNotEmpty() }
    if (ws.size == 2) return ws[0] to ws[1]
    val p = s.replace(PAIR_SEP, "|").split('|').filter { it.isNotEmpty() }
    if (p.size != 2) return null
    return p[0] to p[1]
}

private fun durationText(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "$h 小时 $m 分" else "$m 分"
}

@Composable
internal fun TrainLookupScreen(
    trainRepo: TrainRepository,
    status: TrainDataStatus,
    onUpdate: () -> Unit,
    trainNo: String,
    stationIdx: Int,
    stationName: String,
    lineIdx: Int,
    lineName: String,
    onOpenTrain: (String) -> Unit,
    onOpenStation: (Int, String) -> Unit,
    onOpenLine: (Int, String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    when {
        trainNo.isNotEmpty() -> TrainLookupTrainPage(trainRepo, trainNo)
        stationIdx >= 0 -> TrainLookupStationPage(
            trainRepo, stationIdx, stationName, onOpenTrain
        )
        lineIdx >= 0 -> TrainLookupLinePage(
            trainRepo, lineIdx, lineName, onOpenTrain
        )
        else -> TrainLookupSearchPage(
            trainRepo = trainRepo,
            status = status,
            query = query,
            onQuery = { query = it },
            onUpdate = onUpdate,
            onOpenTrain = onOpenTrain,
            onOpenStation = onOpenStation,
            onOpenLine = onOpenLine
        )
    }
}

@Composable
private fun TrainLookupSearchPage(
    trainRepo: TrainRepository,
    status: TrainDataStatus,
    query: String,
    onQuery: (String) -> Unit,
    onUpdate: () -> Unit,
    onOpenTrain: (String) -> Unit,
    onOpenStation: (Int, String) -> Unit,
    onOpenLine: (Int, String) -> Unit
) {
    var trains by remember { mutableStateOf<List<TrainSummary>>(emptyList()) }
    var stations by remember { mutableStateOf<List<StationSummary>>(emptyList()) }
    var lines by remember { mutableStateOf<List<LineSummary>>(emptyList()) }
    var pairFrom by remember { mutableStateOf<StationSummary?>(null) }
    var pairTo by remember { mutableStateOf<StationSummary?>(null) }
    var pairRows by remember { mutableStateOf<List<PairTrain>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val hasData = status.version.isNotEmpty()

    LaunchedEffect(query, hasData) {
        if (!hasData || query.isBlank()) {
            trains = emptyList()
            stations = emptyList()
            lines = emptyList()
            pairFrom = null
            pairTo = null
            pairRows = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(220)
        /* Segment query ("成都东 上海"): both halves must be exact station
         * names.  Same precedence as cr: whitespace first, then separators. */
        val tokens = splitPairQuery(query)
        val a: StationSummary? = tokens?.let { trainRepo.stationExact(it.first) }
        val b: StationSummary? = tokens?.let { trainRepo.stationExact(it.second) }
        if (a != null && b != null && a.idx != b.idx) {
            pairFrom = a
            pairTo = b
            pairRows = trainRepo.pairTrains(a.idx, b.idx)
        } else {
            pairFrom = null
            pairTo = null
            pairRows = emptyList()
        }
        trains = trainRepo.searchTrains(query)
        stations = trainRepo.searchStations(query)
        lines = trainRepo.searchLines(query)
        searching = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxWidth().background(Color.White).padding(12.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                placeholder = { Text("车次 / 车站 / 线路 / 区间，如 V996、北京、成都东 上海", fontSize = 14.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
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
                CircularProgressIndicator(
                    Modifier.width(26.dp).height(26.dp),
                    strokeWidth = 2.dp
                )
            }
            return@Column
        }

        if (query.isBlank()) {
            LookupHintCard(
                title = "查车次／车站／线路／区间",
                body = "数据版本 ${status.version}" +
                    (if (status.trainCount > 0) " · ${status.trainCount} 趟车" else "") +
                    "。输入关键字即可检索，不需要联网。也可以查区间，例如：成都东 上海、北京南 上海虹桥。",
                action = null,
                onAction = null
            )
            return@Column
        }

        val hasPair = pairFrom != null && pairTo != null
        if (trains.isEmpty() && stations.isEmpty() && lines.isEmpty() && !hasPair) {
            Box(Modifier.fillMaxWidth().padding(top = 32.dp), Alignment.Center) {
                Text(
                    "没有找到“$query”",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            return@Column
        }

        LazyColumn(Modifier.fillMaxSize()) {
            val pf = pairFrom
            val pt = pairTo
            if (pf != null && pt != null) {
                item { LookupSection("区段 ${pf.name} → ${pt.name}", pairRows.size) }
                if (pairRows.isEmpty()) {
                    item {
                        Text(
                            "没有车次同时途经 ${pf.name} 和 ${pt.name}（且顺序为先 ${pf.name} 后 ${pt.name}）。",
                            fontSize = 12.sp,
                            color = Color(LOOKUP_MUTED),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                } else {
                    items(pairRows, key = { "p${it.no}" }) { r ->
                        LookupPairRow(r) { onOpenTrain(r.no) }
                    }
                }
            }
            if (trains.isNotEmpty()) {
                item { LookupSection("车次", trains.size) }
                items(trains, key = { "t${it.no}" }) { t ->
                    LookupRow(
                        title = if (t.label.isNotEmpty() && t.label != t.no) t.label else t.no,
                        trailing = null,
                        detail = listOfNotNull(
                            t.from.takeIf { it.isNotEmpty() && it != "?" }
                                ?.let { "$it → ${t.to}" },
                            t.no.takeIf { it != t.label }
                        ).joinToString(" · ")
                    ) { onOpenTrain(t.no) }
                }
            }
            if (stations.isNotEmpty()) {
                item { LookupSection("车站", stations.size) }
                items(stations, key = { "s${it.idx}" }) { s ->
                    LookupRow(
                        title = s.name,
                        trailing = "${s.trains} 趟",
                        detail = null
                    ) { onOpenStation(s.idx, s.name) }
                }
            }
            if (lines.isNotEmpty()) {
                item { LookupSection("线路", lines.size) }
                items(lines, key = { "l${it.idx}" }) { l ->
                    LookupRow(
                        title = l.name,
                        trailing = "${l.trains} 趟",
                        detail = "${l.stations} 站 · ${l.km} km"
                    ) { onOpenLine(l.idx, l.name) }
                }
            }
        }
    }
}

@Composable
private fun LookupSection(title: String, count: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFF4F7FB))
            .padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(LOOKUP_BLUE))
        Spacer(Modifier.width(6.dp))
        Text("$count", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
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
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER)))
    }
}

@Composable
private fun LookupPairRow(row: PairTrain, onClick: () -> Unit) {
    val times = buildString {
        append("发 ").append(fmtTrainMin(row.dep))
        append(" → 到 ").append(fmtTrainMin(row.arr))
        val dep = row.dep
        val arr = row.arr
        if (dep != null && arr != null && arr >= dep) {
            append(" · ").append(durationText(arr - dep))
        }
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (row.label.isNotEmpty()) row.label else row.no,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    times,
                    fontSize = 11.sp,
                    color = Color(LOOKUP_MUTED),
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "${row.km} km",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    "${row.stops} 站",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LOOKUP_BORDER)))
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
private fun TrainLookupTrainPage(trainRepo: TrainRepository, no: String) {
    var info by remember(no) { mutableStateOf<TrainInfo?>(null) }
    var loading by remember(no) { mutableStateOf(true) }
    LaunchedEffect(no) {
        loading = true
        info = trainRepo.byNumber(no)
        loading = false
    }
    if (loading) {
        Box(Modifier.fillMaxSize().padding(top = 28.dp), Alignment.Center) {
            CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
        }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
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

@Composable
private fun TrainLookupStationPage(
    trainRepo: TrainRepository,
    idx: Int,
    name: String,
    onOpenTrain: (String) -> Unit
) {
    var rows by remember(idx) { mutableStateOf<List<StationTrain>>(emptyList()) }
    var loading by remember(idx) { mutableStateOf(true) }
    LaunchedEffect(idx) {
        loading = true
        rows = trainRepo.stationTrains(idx)
        loading = false
    }
    if (loading) {
        Box(Modifier.fillMaxSize().padding(top = 28.dp), Alignment.Center) {
            CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
        }
        return
    }
    if (rows.isEmpty()) {
        LookupHintCard(
            title = "没有经过本站的车次",
            body = "车站索引里没有 $name 的记录，可能这版数据还没有收录。",
            action = null,
            onAction = null
        )
        return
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

@Composable
private fun TrainLookupLinePage(
    trainRepo: TrainRepository,
    idx: Int,
    name: String,
    onOpenTrain: (String) -> Unit
) {
    var rows by remember(idx) { mutableStateOf<List<LineTrain>>(emptyList()) }
    var loading by remember(idx) { mutableStateOf(true) }
    LaunchedEffect(idx) {
        loading = true
        rows = trainRepo.lineTrains(idx)
        loading = false
    }
    if (loading) {
        Box(Modifier.fillMaxSize().padding(top = 28.dp), Alignment.Center) {
            CircularProgressIndicator(Modifier.width(26.dp).height(26.dp), strokeWidth = 2.dp)
        }
        return
    }
    if (rows.isEmpty()) {
        LookupHintCard(
            title = "没有这条线路的车次",
            body = "线路索引里没有 $name 的记录，可能这版数据还没有收录。",
            action = null,
            onAction = null
        )
        return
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
