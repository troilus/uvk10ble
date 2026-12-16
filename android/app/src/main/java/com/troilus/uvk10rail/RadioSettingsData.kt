package com.troilus.uvk10rail

import kotlin.math.abs

/*
 * 电台设置 — the EEPROM setting table of the offline RAIL TNC page
 * (_offline/railtnc/js/radio-settings.js), ported to Kotlin.
 *
 * Two address maps, chosen by the 机型 setting:
 *   K1 / K5 V3  0xA000 (0x170) + 0xB140 (0x10) + 0xB188 (0x08)
 *   K5/K6 V1    0x0E70 (0xD8)  + 0x1F40 (0x10) + 0x1FF0 (0x08)
 *
 * Items carry the web's address / mask / shift and either an option list or a
 * getter+setter pair for the bit-packed fields (RX mode, MON slots, ...).
 */

enum class RsKind { ENUM, RANGE, CUSTOM }

/** A block of EEPROM bytes with per-byte dirty tracking. */
class RsMem {

    class Part(val base: Int, val bytes: ByteArray) {
        var dirty = false
    }

    private val parts = ArrayList<Part>()

    fun add(base: Int, bytes: ByteArray) {
        parts.add(Part(base, bytes))
    }

    private fun part(addr: Int): Part? =
        parts.firstOrNull { addr >= it.base && addr < it.base + it.bytes.size }

    fun u8(addr: Int): Int =
        part(addr)?.let { it.bytes[addr - it.base].toInt() and 0xFF } ?: 0xFF

    fun setU8(addr: Int, value: Int, mask: Int = 0xFF, shift: Int = 0) {
        val p = part(addr) ?: return
        val i = addr - p.base
        val old = p.bytes[i].toInt() and 0xFF
        p.bytes[i] = ((old and mask.inv()) or ((value shl shift) and mask)).toByte()
        p.dirty = true
    }

    fun u16(addr: Int): Int = u8(addr) or (u8(addr + 1) shl 8)

    fun setU16(addr: Int, value: Int) {
        setU8(addr, value and 0xFF)
        setU8(addr + 1, (value shr 8) and 0xFF)
    }

    fun dirtyParts(): List<Part> = parts.filter { it.dirty }

    fun clearDirty() {
        parts.forEach { it.dirty = false }
    }
}

/** One editable setting. */
class RsItem(
    val id: String,
    val label: String,
    val group: String,
    val kind: RsKind,
    val addr: Int = 0,
    val mask: Int = 0xFF,
    val shift: Int = 0,
    /** value -> text, also used for range items. */
    val options: List<Pair<Int, String>>? = null,
    val min: Int = 0,
    val max: Int = 0,
    val getter: (RsMem) -> Int,
    val setter: (RsMem, Int) -> Unit,
    val note: String = ""
) {
    fun labelFor(value: Int): String =
        options?.firstOrNull { it.first == value }?.second ?: value.toString()
}

object RsData {

    val GROUP_TITLES = linkedMapOf(
        "radio" to "收发",
        "keys" to "按键",
        "audio" to "音频",
        "power" to "电源",
        "display" to "显示",
        "scan" to "扫描",
        "service" to "服务",
        "lbj" to "LBJ / TDCS"
    )

    fun partsFor(model: String): List<Pair<Int, Int>> = when (model) {
        "v1" -> listOf(0x0E70 to 0xD8, 0x1F40 to 0x10, 0x1FF0 to 0x08)
        else -> listOf(0xA000 to 0x170, 0xB140 to 0x10, 0xB188 to 0x08)
    }

    fun items(model: String, edition: String): List<RsItem> =
        if (model == "v1") k5Items() else k1Items(edition)

    /* ---------------------------- helpers ------------------------------- */

    private fun mmss(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        return "%02dm:%02ds".format(s / 60, s % 60)
    }

    private fun signedTenths(tenths: Int): String {
        val neg = tenths < 0
        val a = abs(tenths)
        return (if (neg) "-" else "+") + "%02d.%d".format(a / 10, a % 10)
    }

    private fun k1MicLabel(index: Int): String {
        val table = intArrayOf(3, 8, 16, 24, 32, 40, 48, 56, 63)
        val mic = table.getOrElse(index) { table[4] }
        return "+${mic / 2}.${(mic % 2) * 5}dB"
    }

    private fun k5MicLabel(index: Int): String {
        val table = intArrayOf(3, 8, 16, 24, 31)
        val mic = table.getOrElse(index) { table[4] }
        return "+${mic / 2}.${mic % 2}dB"
    }

    private fun rangeOptions(min: Int, max: Int, label: (Int) -> String): List<Pair<Int, String>> =
        (min..max).map { it to label(it) }

    private fun channelOptions(max: Int, zeroLabel: String? = null): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>(max + 1)
        if (zeroLabel != null) out.add(0 to zeroLabel)
        for (n in 1..max) out.add(n to "M$n")
        return out
    }

    private fun enum(
        id: String,
        label: String,
        addr: Int,
        mask: Int,
        shift: Int,
        options: List<Pair<Int, String>>,
        group: String,
        note: String = ""
    ) = RsItem(
        id = id, label = label, group = group, kind = RsKind.ENUM,
        addr = addr, mask = mask, shift = shift, options = options,
        getter = { m -> (m.u8(addr) and mask) shr shift },
        setter = { m, v -> m.setU8(addr, v, mask, shift) },
        note = note
    )

    private fun bool(id: String, label: String, addr: Int, mask: Int, shift: Int, group: String) =
        enum(
            id, label, addr, mask, shift,
            listOf(0 to "关", 1 to "开"), group
        )

    private fun range(
        id: String,
        label: String,
        addr: Int,
        min: Int,
        max: Int,
        group: String,
        mask: Int = 0xFF,
        shift: Int = 0
    ) = RsItem(
        id = id, label = label, group = group, kind = RsKind.RANGE,
        addr = addr, min = min, max = max, mask = mask, shift = shift,
        options = rangeOptions(min, max) { it.toString() },
        getter = { m -> (m.u8(addr) and mask) shr shift },
        setter = { m, v -> m.setU8(addr, v.coerceIn(min, max), mask, shift) }
    )

    private fun custom(
        id: String,
        label: String,
        group: String,
        getter: (RsMem) -> Int,
        setter: (RsMem, Int) -> Unit,
        options: List<Pair<Int, String>>? = null,
        min: Int = 0,
        max: Int = 0,
        note: String = ""
    ) = RsItem(
        id = id, label = label, group = group,
        kind = if (options != null) RsKind.ENUM else RsKind.CUSTOM,
        options = options, min = min, max = max,
        getter = getter, setter = setter, note = note
    )

    /* ------------------------------ K1 ---------------------------------- */

    private fun k1Actions(edition: String): List<Pair<Int, String>> {
        val base = mutableListOf(
            0 to "无", 1 to "手电", 2 to "功率", 3 to "监听", 4 to "扫描",
            7 to "FM 收音机", 9 to "锁键盘", 10 to "VFO A/B", 11 to "VFO/信道",
            12 to "模式", 14 to "接收模式", 15 to "仅主信道", 16 to "PTT",
            17 to "宽/窄", 19 to "静音", 21 to "提示音呼叫", 22 to "LBJ 窗口",
            23 to "TDCS 窗口", 24 to "消息窗口"
        )
        if (edition == "fusion") base.add(8, 8 to "1750Hz")
        else base.add(25 to "KLW 窗口")
        return base.map { it.first to it.second }
    }

    private fun k1MonConfigured(m: RsMem): Boolean {
        for (addr in intArrayOf(0xA0F0, 0xA0F6)) {
            val w = m.u16(addr)
            if ((w and 0x8000) != 0 && (w and 0x7FFF) <= 1023) return true
        }
        return false
    }

    private fun k1Items(edition: String): List<RsItem> {
        val actions = k1Actions(edition)
        val items = ArrayList<RsItem>()

        items.add(range("sql", "静噪", 0xA001, 0, 9, "radio"))
        items.add(
            custom(
                "rxmode", "接收模式", "radio",
                getter = { m ->
                    val dual = m.u8(0xA00C)
                    when {
                        dual == 0 -> 0
                        dual == 3 && k1MonConfigured(m) -> 2
                        else -> 1
                    }
                },
                setter = { m, v ->
                    val tx = m.u8(0xA0C3) and 1
                    when (v) {
                        0 -> {
                            m.setU8(0xA00C, 0)
                            m.setU8(0xA00A, 0)
                        }
                        2 -> {
                            val full = k1MonConfigured(m)
                            m.setU8(0xA00C, if (full) 3 else tx + 1)
                            m.setU8(0xA00A, tx + 1)
                        }
                        else -> {
                            m.setU8(0xA00C, tx + 1)
                            m.setU8(0xA00A, tx + 1)
                        }
                    }
                },
                options = listOf(0 to "仅主信道", 1 to "双守", 2 to "全守"),
                note = "全守需先设置 MON3/MON4"
            )
        )
        items.add(
            enum(
                "tot", "发射超时", 0xA002, 0xFF, 0,
                rangeOptions(5, 179) { mmss((it + 1) * 5) }, "radio"
            )
        )
        items.add(
            enum(
                "totalt", "发射超时提示", 0xA15E, 0xF0, 4,
                listOf(0 to "关", 1 to "声音", 2 to "可视", 3 to "全部"), "radio"
            )
        )
        items.add(
            enum(
                "eotalt", "发射结束提示", 0xA15E, 0x0F, 0,
                listOf(0 to "关", 1 to "声音", 2 to "可视", 3 to "全部"), "radio"
            )
        )
        items.add(
            enum(
                "keylock", "自动键盘锁", 0xA0AE, 0xFF, 0,
                rangeOptions(0, 40) { if (it == 0) "OFF" else mmss(it * 15) }, "keys"
            )
        )
        items.add(
            enum(
                "setlck", "锁键范围", 0xA15D, 0x20, 5,
                listOf(0 to "按键", 1 to "按键+PTT"), "keys"
            )
        )
        items.add(
            enum(
                "setptt", "一键通模式", 0xA15F, 0x01, 0,
                listOf(0 to "Classic", 1 to "OnePush"), "keys"
            )
        )
        items.add(
            enum(
                "mic", "麦克风增益", 0xA007, 0xFF, 0,
                rangeOptions(0, 8) { k1MicLabel(it) }, "audio"
            )
        )
        items.add(
            enum(
                "batsav", "省电模式", 0xA00B, 0xFF, 0,
                rangeOptions(0, 5) { if (it == 0) "OFF" else "1:$it" }, "power"
            )
        )
        items.add(
            enum(
                "battxt", "电池显示", 0xA157, 0x0C, 2,
                listOf(0 to "无", 1 to "电压", 2 to "百分比", 3 to "两者"), "display"
            )
        )
        items.add(
            enum(
                "battyp", "电池类型", 0xA0C4, 0xFF, 0,
                listOf(
                    0 to "1600mAh K5", 1 to "2200mAh K5", 2 to "3500mAh K5",
                    3 to "1400mAh K1", 4 to "2500mAh K1"
                ), "power"
            )
        )
        items.add(
            enum(
                "chdisp", "信道显示", 0xA009, 0xFF, 0,
                listOf(0 to "频率", 1 to "信道号", 2 to "名称", 3 to "名称+频率"),
                "display"
            )
        )
        items.add(
            enum(
                "ponmsg", "开机显示", 0xA0AF, 0xFF, 0,
                if (edition == "lbj") {
                    listOf(0 to "全部", 1 to "声音", 2 to "信息", 3 to "电压", 4 to "无")
                } else {
                    listOf(
                        0 to "全部", 1 to "声音", 2 to "信息", 3 to "电压",
                        4 to "标志", 5 to "无"
                    )
                }, "display"
            )
        )
        items.add(
            enum(
                "bltime", "背光时间", 0xA00D, 0xFF, 0,
                rangeOptions(0, 61) {
                    when (it) {
                        0 -> "OFF"
                        61 -> "ON"
                        else -> mmss(it * 5)
                    }
                }, "display"
            )
        )
        items.add(
            enum(
                "bltxrx", "收发背光", 0xA157, 0xC0, 6,
                listOf(0 to "关", 1 to "发射", 2 to "接收", 3 to "收发"), "display"
            )
        )
        items.add(range("blmin", "屏幕亮度最低", 0xA008, 0, 9, "display", 0xF0, 4))
        items.add(range("blmax", "屏幕亮度最高", 0xA008, 1, 10, "display", 0x0F, 0))
        items.add(bool("beep", "按键音", 0xA0A8, 0x01, 0, "audio"))
        items.add(range("setctr", "对比度", 0xA15D, 1, 15, "display", 0x0F, 0))
        items.add(
            enum(
                "setpwr", "发射功率档", 0xA15F, 0xF0, 4,
                listOf(
                    0 to "LOW 1 <20mW", 1 to "LOW 2 125mW", 2 to "LOW 3 250mW",
                    3 to "LOW 4 500mW", 4 to "LOW 5 1W", 5 to "MID 2W", 6 to "HIGH 5W"
                ), "power"
            )
        )
        items.add(
            enum(
                "roger", "提示音", 0xA0C1, 0xFF, 0,
                if (edition == "lbj") {
                    listOf(0 to "关", 1 to "Roger", 2 to "滴滴")
                } else {
                    listOf(0 to "关", 1 to "Roger", 2 to "滴滴", 3 to "APRS")
                }, "audio"
            )
        )
        items.add(bool("ste", "尾音消除", 0xA00E, 0x01, 0, "audio"))
        items.add(
            enum(
                "rpste", "中继尾音", 0xA0C2, 0xFF, 0,
                rangeOptions(0, 10) { if (it == 0) "OFF" else "$it*100ms" }, "audio"
            )
        )
        items.add(
            enum(
                "setnav", "导航键", 0xA004, 0x40, 6,
                listOf(0 to "左右（UV-K1）", 1 to "上下（UV-K5）"), "keys"
            )
        )
        items.add(
            enum(
                "setvol", "音量/音频增益", 0xB18E, 0xFF, 0,
                rangeOptions(0, 63) { if (it == 0) "OFF" else "%02d".format(it) }, "audio"
            )
        )
        items.add(
            enum(
                "dedgan", "解码增益", 0xA158, 0xFF, 0,
                rangeOptions(0, 123) {
                    if (it == 0) "OFF" else signedTenths(5 * (it - 114))
                }, "lbj"
            )
        )
        items.add(
            custom(
                "batcal", "电池校准", "service",
                getter = { m -> m.u16(0xB146) },
                setter = { m, v -> m.setU16(0xB146, v.coerceIn(1500, 3500)) },
                min = 1500, max = 3500, note = "1500–3500"
            )
        )
        items.add(
            custom(
                "onecall", "一键呼叫信道", "scan",
                getter = { m -> (m.u16(0xA135) and 0x7FF) + 1 },
                setter = { m, v -> m.setU16(0xA135, (v - 1).coerceIn(0, 1023)) },
                options = channelOptions(1024), note = "M1–M1024"
            )
        )
        items.add(enum("f1short", "侧键 1 短按", 0xA0A9, 0xFF, 0, actions, "keys"))
        items.add(enum("f1long", "侧键 1 长按", 0xA0AA, 0xFF, 0, actions, "keys"))
        items.add(enum("f2short", "侧键 2 短按", 0xA0AB, 0xFF, 0, actions, "keys"))
        items.add(enum("f2long", "侧键 2 长按", 0xA0AC, 0xFF, 0, actions, "keys"))
        items.add(enum("mlong", "M 键长按", 0xA0A8, 0xFE, 1, actions, "keys"))

        items.add(
            enum(
                "lbjpop", "LBJ 弹窗停留", 0xA0C5, 0xFF, 0,
                listOf(0 to "常驻", 1 to "3s", 2 to "5s", 3 to "10s", 4 to "60s"), "lbj"
            )
        )
        items.add(bool("lbjlog", "LBJ 日志", 0xA0C6, 0xFF, 0, "lbj"))
        items.add(
            enum(
                "lbjnum", "LBJ 号牌格式", 0xA0C7, 0xFF, 0,
                listOf(0 to "完整", 1 to "简略"), "lbj"
            )
        )
        items.add(
            if (edition == "lbj") {
                enum(
                    "lbjlang", "线路名/语言", 0xA0F3, 0xFF, 0,
                    listOf(0 to "中文", 1 to "English", 2 to "English+线路名"), "lbj"
                )
            } else {
                enum(
                    "lbjrt", "线路名格式", 0xA0F3, 0xFF, 0,
                    listOf(0 to "中文", 1 to "拼音"), "lbj"
                )
            }
        )
        items.add(
            enum(
                "lbjalt", "LBJ 提示方式", 0xA0E9, 0x03, 0,
                listOf(0 to "关", 1 to "LED", 2 to "声音", 3 to "声音+LED"), "lbj"
            )
        )
        items.add(bool("lbjmut", "LBJ 解码静音", 0xA0E9, 0x04, 2, "lbj"))
        items.add(
            enum(
                "tdcpop", "TDCS 弹窗停留", 0xA0F4, 0xFF, 0,
                listOf(0 to "常驻", 1 to "3s", 2 to "5s", 3 to "10s", 4 to "60s"), "lbj"
            )
        )
        items.add(
            enum(
                "tdcalt", "TDCS 提示方式", 0xA0EA, 0x03, 0,
                listOf(0 to "关", 1 to "LED", 2 to "声音", 3 to "声音+LED"), "lbj"
            )
        )
        items.add(bool("tdcmut", "TDCS 解码静音", 0xA0EA, 0x04, 2, "lbj"))
        if (edition == "lbj") {
            items.add(
                enum(
                    "klwpop", "KLW 弹窗停留", 0xA0F5, 0xFF, 0,
                    listOf(0 to "常驻", 1 to "3s", 2 to "5s", 3 to "10s", 4 to "60s"), "lbj"
                )
            )
            items.add(
                enum(
                    "klwalt", "KLW 提示方式", 0xA0EB, 0x03, 0,
                    listOf(0 to "关", 1 to "LED", 2 to "声音", 3 to "声音+LED"), "lbj"
                )
            )
            items.add(bool("klwmut", "KLW 解码静音", 0xA0EB, 0x04, 2, "lbj"))
        }
        items.add(
            custom(
                "mon3", "全守信道 3", "lbj",
                getter = { m ->
                    val w = m.u16(0xA0F0)
                    if ((w and 0x8000) == 0) 0 else {
                        val ch = w and 0x7FFF
                        if (ch <= 1023) ch + 1 else 0
                    }
                },
                setter = { m, v ->
                    m.setU16(0xA0F0, if (v in 1..1024) 0x8000 or (v - 1) else 0xFFFF)
                },
                options = channelOptions(1024, "--"), note = "M1–M1024，-- 为未设置"
            )
        )
        items.add(
            custom(
                "mon4", "全守信道 4", "lbj",
                getter = { m ->
                    val w = m.u16(0xA0F6)
                    if ((w and 0x8000) == 0) 0 else {
                        val ch = w and 0x7FFF
                        if (ch <= 1023) ch + 1 else 0
                    }
                },
                setter = { m, v ->
                    m.setU16(0xA0F6, if (v in 1..1024) 0x8000 or (v - 1) else 0xFFFF)
                },
                options = channelOptions(1024, "--"), note = "M1–M1024，-- 为未设置"
            )
        )
        return items
    }

    /* ------------------------------ K5 V1 -------------------------------- */

    private fun k5Items(): List<RsItem> {
        val actions = listOf(
            0 to "无", 2 to "功率", 3 to "监听", 4 to "扫描", 9 to "锁键盘",
            10 to "VFO A/B", 11 to "VFO/信道", 12 to "模式", 14 to "接收模式",
            15 to "仅主信道", 16 to "PTT", 17 to "宽/窄", 19 to "静音"
        )
        val items = ArrayList<RsItem>()
        items.add(range("sql", "静噪", 0x0E71, 0, 9, "radio"))
        items.add(
            custom(
                "rxmode", "接收模式", "radio",
                getter = { m -> if (m.u8(0x0E7C) != 0 || m.u8(0x0E7A) != 0) 1 else 0 },
                setter = { m, v ->
                    val tx = m.u8(0x0EAB) and 1
                    m.setU8(0x0E7C, if (v != 0) tx + 1 else 0)
                    m.setU8(0x0E7A, if (v != 0) tx + 1 else 0)
                },
                options = listOf(0 to "仅主信道", 1 to "双守")
            )
        )
        items.add(
            enum(
                "setlck", "锁键范围", 0x1FF5, 0x20, 5,
                listOf(0 to "按键", 1 to "按键+PTT"), "keys"
            )
        )
        items.add(
            enum(
                "mic", "麦克风增益", 0x0E77, 0xFF, 0,
                rangeOptions(0, 4) { k5MicLabel(it) }, "audio"
            )
        )
        items.add(
            enum(
                "batsav", "省电模式", 0x0E7B, 0xFF, 0,
                rangeOptions(0, 5) { if (it == 0) "OFF" else "1:$it" }, "power"
            )
        )
        items.add(
            enum(
                "battxt", "电池显示", 0x0F47, 0x0C, 2,
                listOf(0 to "无", 1 to "电压", 2 to "百分比"), "display"
            )
        )
        items.add(
            enum(
                "battyp", "电池类型", 0x0EAC, 0xFF, 0,
                listOf(0 to "1600mAh", 1 to "2200mAh", 2 to "3500mAh"), "power"
            )
        )
        items.add(
            enum(
                "chdisp", "信道显示", 0x0E79, 0xFF, 0,
                listOf(0 to "频率", 1 to "信道号", 2 to "名称", 3 to "名称+频率"),
                "display"
            )
        )
        items.add(
            enum(
                "bltime", "背光时间", 0x0E7D, 0xFF, 0,
                rangeOptions(0, 61) {
                    when (it) {
                        0 -> "OFF"
                        61 -> "ON"
                        else -> mmss(it * 5)
                    }
                }, "display"
            )
        )
        items.add(
            custom(
                "batcal", "电池校准", "service",
                getter = { m -> m.u16(0x1F46) },
                setter = { m, v -> m.setU16(0x1F46, v.coerceIn(1600, 2200)) },
                min = 1600, max = 2200, note = "1600–2200"
            )
        )
        items.add(enum("f1short", "侧键 1 短按", 0x0E91, 0xFF, 0, actions, "keys"))
        items.add(enum("f1long", "侧键 1 长按", 0x0E92, 0xFF, 0, actions, "keys"))
        items.add(enum("f2short", "侧键 2 短按", 0x0E93, 0xFF, 0, actions, "keys"))
        items.add(enum("f2long", "侧键 2 长按", 0x0E94, 0xFF, 0, actions, "keys"))
        items.add(enum("mlong", "M 键长按", 0x0E90, 0xFE, 1, actions, "keys"))
        return items
    }
}
