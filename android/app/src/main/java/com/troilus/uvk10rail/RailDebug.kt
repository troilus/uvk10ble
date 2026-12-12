package com.troilus.uvk10rail

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory diagnostics for the link + ingest path.
 *
 * The app used to lose pages silently: the radio queue is drained by a poll,
 * the frames are parsed, merged and gated, and any of those steps could throw
 * a page away without a trace.  This ring keeps the last few hundred events so
 * the phone itself can answer "did the page arrive, and what did we do with
 * it" during a field test.
 *
 * Not persisted: a fresh process starts empty.
 */
object RailDebug {

    private const val MAX_LINES = 400
    private const val MAX_ADDRS = 12

    data class Snapshot(
        val lines: List<String>,
        val bodies: Int,        // bodies that carried at least one record
        val records: Int,
        val drops: Int,
        val lastBodyMs: Long,
        val addrs: List<Pair<Long, Int>>,
        val lastNote: String,
        val pushes: Int = 0,
        val polls: Int = 0,
        val emptyBodies: Int = 0
    )

    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lines = ArrayDeque<String>()
    private val addrs = HashMap<Long, Int>()

    private var bodies = 0
    private var records = 0
    private var drops = 0
    private var pushes = 0
    private var polls = 0
    private var emptyBodies = 0
    private var lastBodyMs = 0L
    private var lastNote = ""

    private val _state = MutableStateFlow(
        Snapshot(emptyList(), 0, 0, 0, 0L, emptyList(), "")
    )
    val state: StateFlow<Snapshot> = _state

    /** One line, e.g. log("USB", "← 0x0741 len=79 ..."). */
    @Synchronized
    fun log(tag: String, text: String) {
        val stamp = fmt.format(Date())
        lines.addLast("$stamp $tag $text")
        while (lines.size > MAX_LINES) lines.removeFirst()
        publish()
    }

    /** A line that is not tied to one body: connect errors, handshakes. */
    @Synchronized
    fun note(text: String) {
        lastNote = text
        log("SYS", text)
    }

    /** Summary of one 0x0741/0x0744 body, before the app's own gates.
     *
     * Since firmware v5.6.19 a decoded page can arrive unsolicited (push)
     * while the 200 ms poll keeps returning empty bodies.  Empty polls are
     * counted but not printed: at 5 Hz they would flush the ring in 80 s and
     * hide the pages we are looking for. */
    @Synchronized
    fun onBody(
        transport: String,
        cmd: Int,
        body: BleProtocol.RailBody,
        push: Boolean = false
    ) {
        if (push) pushes++ else polls++
        drops += body.drops
        if (body.records.isEmpty()) {
            emptyBodies++
            if (body.drops == 0) return
        }
        bodies++
        lastBodyMs = System.currentTimeMillis()

        val head = "%s ← %04X len=%d drops=%d mode=%d rssi=%d recs=%d".format(
            Locale.US, if (push) "PUSH" else "POLL", cmd,
            body.len, body.drops, body.mode, body.rssi, body.records.size
        )
        val detail = StringBuilder(head)
        for (r in body.records) {
            if (r.type == 1) {
                val key = r.addr.toLong()
                addrs[key] = (addrs[key] ?: 0) + 1
                detail.append(" | t1 a=%d n=%d f=%d".format(
                    Locale.US, r.addr.toLong(), r.bcd.length, r.functionBits
                ))
            } else {
                detail.append(" | t2 n=%d".format(Locale.US, r.frame.size))
            }
        }
        log(transport.ifEmpty { "LINK" }, detail.toString())
    }

    /** What ingest decided about one page. */
    @Synchronized
    fun onRecord(text: String) {
        records++
        log("ING", text)
    }

    @Synchronized
    fun clear() {
        lines.clear()
        addrs.clear()
        bodies = 0
        records = 0
        drops = 0
        pushes = 0
        polls = 0
        emptyBodies = 0
        lastBodyMs = 0L
        lastNote = ""
        publish()
    }

    /** Plain-text dump for the share sheet / clipboard. */
    @Synchronized
    fun dump(): String {
        val sb = StringBuilder()
        sb.append("LBJ 调试日志 ").append(fmt.format(Date())).append('\n')
        sb.append("收包 ").append(bodies)
            .append(" · 记录 ").append(records)
            .append(" · 推送 ").append(pushes)
            .append(" · 轮询 ").append(polls)
            .append(" · 空轮询 ").append(emptyBodies)
            .append(" · 电台丢弃 ").append(drops).append('\n')
        sb.append("地址统计: ").append(
            addrs.entries.sortedByDescending { it.value }
                .joinToString(" ") { "${it.key}x${it.value}" }
        ).append('\n')
        sb.append("----\n")
        for (line in lines) sb.append(line).append('\n')
        return sb.toString()
    }

    private fun publish() {
        _state.value = Snapshot(
            lines = lines.toList(),
            bodies = bodies,
            records = records,
            drops = drops,
            lastBodyMs = lastBodyMs,
            addrs = addrs.entries.sortedByDescending { it.value }
                .take(MAX_ADDRS)
                .map { it.key to it.value },
            lastNote = lastNote,
            pushes = pushes,
            polls = polls,
            emptyBodies = emptyBodies
        )
    }
}
