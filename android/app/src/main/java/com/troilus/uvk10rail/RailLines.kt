package com.troilus.uvk10rail

import android.content.Context
import org.json.JSONObject

/** One line of the China Railway line-number catalogue (OpenRailwayMap wiki). */
data class RailLine(val no: String, val name: String, val group: String, val bureau: String)

/**
 * 中国铁路线路编号图鉴，来自 OpenRailwayMap wiki
 * 「OpenRailwayMap/China Railway Line Number」的线路表（assets/rail_lines.json）：
 * 线编号 + 线名 + 分组（跨局干线 / 各铁路局管内 / 客运专线）+ 局名。
 *
 * LBJ 详情页的线路名（GB2312，如 京沪线、京广高速、京广高）按线名匹配到图鉴：
 * 去掉末尾「线」、把「高铁」归一成「高速」；「高速」线额外接受「XX高 / XX高铁」。
 */
class RailLineCatalog(val lines: List<RailLine>, val groups: List<Pair<String, String>>) {

    private val byNo = lines.associateBy { it.no }
    private val groupName = groups.toMap()
    private val index: Map<String, List<RailLine>> = buildIndex(lines)

    fun line(no: String): RailLine? = byNo[no]
    fun display(no: String): String = byNo[no]?.let { "${it.name}（${it.no}）" } ?: no
    fun groupLabel(id: String): String = groupName[id] ?: id
    fun groupIds(): List<String> = groups.map { it.first }
    fun trunkNos(): List<String> = lines.filter { it.group == "trunk" }.map { it.no }

    /** Matches an LBJ 线路名 (京沪线 / 京广高速 / 京广高) to catalogue lines. */
    fun match(routeName: String): List<RailLine> {
        val n = normalize(routeName)
        if (n.isEmpty()) return emptyList()
        return index[n] ?: emptyList()
    }

    /** Exact match, then punctuation/extra-letter strip, then 1–2 char typo
     *  tolerance.  Returns [] when nothing plausible matches. */
    fun resolve(routeName: String): List<RailLine> {
        val n = normalize(routeName)
        if (n.isEmpty()) return emptyList()
        index[n]?.let { return it }
        var base = n.replace(Regex("[（）()·_\\-\\[\\]?]"), "").replace(Regex("[A-Za-z]+$"), "")
        if (base.isEmpty()) base = n
        index[base]?.let { return it }
        val candidates = ArrayList<Pair<Int, String>>()
        for ((key, _) in index) {
            if (kotlin.math.abs(key.length - base.length) > 2) continue
            val d = editDistance(key, base)
            val limit = if (base.length >= 5) 2 else 1
            if (d <= limit) candidates.add(d to key)
        }
        if (candidates.isEmpty()) return emptyList()
        val prefix = candidates.filter { base.startsWith(it.second) || it.second.startsWith(base) }
        val pick = if (prefix.isNotEmpty()) {
            prefix.sortedWith(compareBy<Pair<Int, String>> { it.second.length }
                .thenBy { it.first }.thenBy { it.second }).first()
        } else {
            candidates.sortedWith(compareBy<Pair<Int, String>> { it.first }
                .thenBy { kotlin.math.abs(it.second.length - base.length) }
                .thenBy { it.second.length }.thenBy { it.second }).first()
        }
        return index[pick.second] ?: emptyList()
    }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    companion object {
        fun normalize(s: String): String {
            var t = s.trim().replace(" ", "").replace("　", "")
            while (t.endsWith("线")) t = t.dropLast(1)
            t = t.replace("高铁", "高速")
            return t
        }

        private fun buildIndex(lines: List<RailLine>): Map<String, List<RailLine>> {
            val map = HashMap<String, MutableList<RailLine>>()
            fun put(key: String, line: RailLine) {
                if (key.isEmpty()) return
                map.getOrPut(key) { ArrayList() }.add(line)
            }
            for (l in lines) {
                val base = normalize(l.name)
                put(base, l)
                if (base.endsWith("高速")) {
                    val stem = base.removeSuffix("高速")
                    put(stem + "高铁", l)
                    put(stem + "高", l)
                }
            }
            return map
        }

        fun load(context: Context): RailLineCatalog {
            return try {
                val text = context.assets.open("rail_lines.json").bufferedReader().use { it.readText() }
                val root = JSONObject(text)
                val groups = ArrayList<Pair<String, String>>()
                root.optJSONArray("groups")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "")
                        if (id.isNotEmpty()) groups.add(id to o.optString("name", id))
                    }
                }
                val lines = ArrayList<RailLine>()
                root.optJSONArray("lines")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONArray(i) ?: continue
                        val no = a.optString(0, "")
                        val name = a.optString(1, "")
                        if (no.isEmpty() || name.isEmpty()) continue
                        lines.add(RailLine(no, name, a.optString(2, ""), a.optString(3, "")))
                    }
                }
                RailLineCatalog(lines, groups)
            } catch (_: Exception) {
                RailLineCatalog(emptyList(), emptyList())
            }
        }
    }
}
