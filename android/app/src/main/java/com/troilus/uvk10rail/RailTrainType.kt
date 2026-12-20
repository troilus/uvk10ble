package com.troilus.uvk10rail

/**
 * Port of the iOS app's RailTrainType.swift (which itself mirrors the railtnc
 * web page's train_type.js, 2026 revision).  Given a train prefix and its
 * number, returns the Chinese 车次类型 shown in the record list.
 *
 * Military train numbers are deliberately excluded here and in
 * RailRepository: the firmware may push a page before its own optional
 * HIDE9 gate, so the filter has to live in the app too.
 */
object RailTrainType {
    private val types = mapOf(
        'X' to "高速旅客列车", 'G' to "高速旅客列车",
        'T' to "高速旅客列车", 'K' to "高速旅客列车",
        'D' to "动集旅客列车", 'C' to "城际旅客列车",
        'S' to "市郊/域旅客列车", 'Z' to "快速旅客列车",
        'N' to "快速旅客列车", 'Y' to "普速旅游",
        'L' to "临时旅客列车"
    )

    private fun band(n: Int, lo: Int, hi: Int) = n in lo..hi

    /** 全部 50 种车次类型名（与 trainType() 的返回值一一对应）。 */
    val ALL_TYPES: List<String> = listOf(
        "高速旅客列车", "动集旅客列车", "城际旅客列车", "市郊/域旅客列车",
        "快速旅客列车", "普速旅游", "临时旅客列车",
        "动车组快运列车", "动车组检测列车", "动车组确认列车",
        "特快城际班列", "快速多式联运班列", "快速城际班列", "快速中欧班列", "快速中亚班列",
        "普快多式联运班列", "普快城际班列", "普快中欧班列", "普快中亚班列",
        "动力集中动车组试运转列车", "动车组试运转列车",
        "普通旅客快车", "普通旅客慢车",
        "跨局普快", "管内普快", "普客", "通勤", "路用", "普慢",
        "技术直达列车", "直通货物列车", "区段货物列车", "摘挂列车", "小运转列车",
        "客车单机", "货车单机",
        "其他试运转列车", "其他路用列车", "路内通勤列车",
        "救援列车", "自备车列车", "超限货物列车", "重载货物列车", "冷藏列车",
        "煤炭直达列车", "石油直达列车", "始发直达列车", "空车直达列车",
        "抢险救灾列车", "回送非图定客车底列车"
    )

    fun blockedTrain(n: Int): Boolean =
        band(n, 90_001, 91_998) || band(n, 93_001, 94_998)

    fun trainType(prefix: String?, number: Int): String {
        val n = number
        if (blockedTrain(n)) return ""

        val p = (prefix ?: "").uppercase().filter { it.isLetter() }
        val key = p.firstOrNull()

        if (p == "DH") {
            return if (band(n, 1, 998) || band(n, 1001, 1998)) "动车组快运列车" else ""
        }
        if (p == "DJ") {
            if (band(n, 1, 998) || band(n, 1001, 1998)) return "动车组检测列车"
            if (band(n, 2001, 9998)) return "动车组确认列车"
            return ""
        }
        if (key == 'B') {
            if (band(n, 1, 198)) return "特快城际班列"
            if (band(n, 201, 998)) return "快速多式联运班列"
            if (band(n, 1001, 1998)) return "快速城际班列"
            if (band(n, 2001, 2998)) return "快速中欧班列"
            if (band(n, 3001, 3998)) return "快速中亚班列"
            if (band(n, 4001, 5998)) return "普快多式联运班列"
            if (band(n, 6001, 7998)) return "普快城际班列"
            if (band(n, 8001, 8998)) return "普快中欧班列"
            if (band(n, 9001, 9998)) return "普快中亚班列"
            return ""
        }
        // Trial-run block wins over the generic single-letter table.
        if (band(n, 55001, 55998)) {
            if (key == 'D') return "动力集中动车组试运转列车"
            if (key == 'X' || key == 'G' || key == 'T' || key == 'K') return "动车组试运转列车"
        }
        if (key == 'V') {
            if (band(n, 6001, 6998)) return "普通旅客快车"
            if (band(n, 7001, 7998)) return "普通旅客慢车"
            return "快速旅客列车"
        }
        if (key != null && types[key] != null) return types[key]!!

        // Prefix-less pages: the old numeric ranges.
        if (band(n, 1001, 1998)) return "跨局普快"
        if (band(n, 2001, 3998)) return "管内普快"
        if (band(n, 4001, 5998)) return "普客"
        if (band(n, 6001, 6198)) return "通勤"
        if (band(n, 6201, 7598)) return "路用"
        if (band(n, 7601, 8998)) return "普慢"
        if (band(n, 10001, 19998)) return "技术直达列车"
        if (band(n, 20001, 29998)) return "直通货物列车"
        if (band(n, 30001, 39998)) return "区段货物列车"
        if (band(n, 40001, 44998)) return "摘挂列车"
        if (band(n, 45001, 49998)) return "小运转列车"
        if (band(n, 50001, 51998)) return "客车单机"
        if (band(n, 52001, 54998)) return "货车单机"
        if (band(n, 55001, 55998)) return "其他试运转列车"
        if (band(n, 56001, 58798)) return "其他路用列车"
        if (band(n, 58801, 58998)) return "路内通勤列车"
        if (band(n, 59001, 59998)) return "救援列车"
        if (band(n, 60001, 69998)) return "自备车列车"
        if (band(n, 70001, 70998)) return "超限货物列车"
        if (band(n, 71001, 77998)) return "重载货物列车"
        if (band(n, 78001, 78998)) return "冷藏列车"
        if (band(n, 80001, 84998)) return "煤炭直达列车"
        if (band(n, 85001, 85998)) return "石油直达列车"
        if (band(n, 86001, 86998)) return "始发直达列车"
        if (band(n, 87001, 89998)) return "空车直达列车"
        if (band(n, 95001, 95998)) return "抢险救灾列车"
        if (band(n, 1, 998)) return "回送非图定客车底列车"
        return ""
    }

    /** D + 0000846 -> D846, exactly like the TNC page header. */
    fun displayTrain(prefix: String, digits: String): String {
        val p = prefix.filter { it.isLetter() }
        val d = digits.dropWhile { it == '0' }
        val number = if (d.isEmpty()) "0" else d
        return if (p.isEmpty()) number else p + number
    }
}
