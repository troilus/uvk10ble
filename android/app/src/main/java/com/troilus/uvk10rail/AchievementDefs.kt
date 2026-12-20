package com.troilus.uvk10rail

import org.json.JSONObject

/**
 * Achievement definitions are data, not code: a small JSON document bundled
 * in assets/achievements.json (offline fallback) and also served from
 * https://lbj.xanyi.eu.org/archive/achievements.json so new achievements can
 * be added without shipping a new APK.
 *
 * Every achievement is one rule over the stats kept by [AchievementEngine]:
 *   rule = { metric, op, target, conds? }
 * where conds are extra conditions that must all hold.  A condition is either
 * another metric comparison or a set check ({ set, any } / { set, all }).
 */

data class AchievementCond(
    val metric: String = "",
    val op: String = ">=",
    val target: Double = 0.0,
    val set: String = "",
    val any: List<String> = emptyList(),
    val all: List<String> = emptyList()
)

data class AchievementRule(
    val metric: String = "",
    val op: String = ">=",
    val target: Double = 0.0,
    val conds: List<AchievementCond> = emptyList(),
    /**
     * Optional per-page condition for repeatable achievements: every newly
     * received page that matches it bumps the achievement's 达成次数.  Uses
     * the same shape as a condition, but evaluated against page.* facts.
     */
    val repeat: AchievementCond? = null
)

data class AchievementCategory(val id: String, val name: String, val order: Int)

/** A named locomotive (毛泽东号 etc.) that the engine recognises from 车型 + 车号. */
data class NamedLoco(
    val key: String,
    val name: String,
    val model: String,
    val aliases: List<String>,
    val number: Int
) {
    fun matches(modelName: String, locoNo: Int): Boolean {
        if (number != locoNo) return false
        val m = modelName.trim().uppercase()
        if (m.isEmpty()) return false
        if (m == model.uppercase()) return true
        return aliases.any { it.uppercase() == m }
    }
}

data class AchievementDef(
    val id: String,
    val category: String,
    val name: String,
    val desc: String,
    val icon: String,
    val rarity: String,
    val hidden: Boolean,
    val points: Int,
    val order: Int,
    val rule: AchievementRule
) {
    val rarityLabel: String
        get() = when (rarity) {
            "rare" -> "稀有"
            "epic" -> "史诗"
            "legendary" -> "传说"
            else -> "普通"
        }
}

data class AchievementCatalog(
    val schema: Int = 1,
    val revision: Int = 0,
    val updated: String = "",
    val categories: List<AchievementCategory> = emptyList(),
    val namedLocos: List<NamedLoco> = emptyList(),
    val achievements: List<AchievementDef> = emptyList()
) {
    fun def(id: String): AchievementDef? = achievements.firstOrNull { it.id == id }

    fun categoryName(id: String): String =
        categories.firstOrNull { it.id == id }?.name ?: id

    companion object {
        val EMPTY = AchievementCatalog()

        /** Parses one definitions document; returns null when unusable. */
        fun parse(text: String): AchievementCatalog? {
            return try {
                val root = JSONObject(text)
                val schema = root.optInt("schema", 1)
                if (schema < 1) return null
                val revision = root.optInt("revision", 0)
                val updated = root.optString("updated", "")
                val cats = ArrayList<AchievementCategory>()
                root.optJSONArray("categories")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "").trim()
                        if (id.isEmpty()) continue
                        cats.add(
                            AchievementCategory(
                                id, o.optString("name", id), o.optInt("order", i + 1)
                            )
                        )
                    }
                }
                val named = ArrayList<NamedLoco>()
                root.optJSONArray("namedLocos")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val key = o.optString("key", "").trim()
                        val model = o.optString("model", "").trim()
                        val number = o.optInt("number", 0)
                        if (key.isEmpty() || model.isEmpty() || number <= 0) continue
                        val aliases = ArrayList<String>()
                        o.optJSONArray("aliases")?.let { a ->
                            for (k in 0 until a.length()) aliases.add(a.optString(k))
                        }
                        named.add(NamedLoco(key, o.optString("name", key), model, aliases, number))
                    }
                }
                val list = ArrayList<AchievementDef>()
                val seen = HashSet<String>()
                root.optJSONArray("achievements")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "").trim()
                        if (id.isEmpty() || !seen.add(id)) continue
                        val rule = parseRule(o.optJSONObject("rule"))
                        if (rule.metric.isEmpty() && rule.conds.isEmpty()) continue
                        list.add(
                            AchievementDef(
                                id = id,
                                category = o.optString("category", ""),
                                name = o.optString("name", id).trim(),
                                desc = o.optString("desc", ""),
                                icon = o.optString("icon", "🏆"),
                                rarity = o.optString("rarity", "common"),
                                hidden = o.optBoolean("hidden", false),
                                points = o.optInt("points", 10),
                                order = o.optInt("order", i + 1),
                                rule = rule
                            )
                        )
                    }
                }
                if (list.isEmpty()) return null
                if (cats.isEmpty()) {
                    for (c in list.map { it.category }.distinct()) {
                        cats.add(AchievementCategory(c, c, cats.size + 1))
                    }
                }
                AchievementCatalog(schema, revision, updated, cats, named, list)
            } catch (_: Exception) {
                null
            }
        }

        private fun parseRule(o: JSONObject?): AchievementRule {
            if (o == null) return AchievementRule()
            val conds = ArrayList<AchievementCond>()
            o.optJSONArray("conds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    conds.add(parseCond(c))
                }
            }
            return AchievementRule(
                metric = o.optString("metric", ""),
                op = o.optString("op", ">="),
                target = o.optDouble("target", 0.0),
                conds = conds,
                repeat = o.optJSONObject("repeat")?.let { parseCond(it) }
            )
        }

        private fun parseCond(o: JSONObject): AchievementCond {
            val any = ArrayList<String>()
            o.optJSONArray("any")?.let { for (i in 0 until it.length()) any.add(it.optString(i)) }
            val all = ArrayList<String>()
            o.optJSONArray("all")?.let { for (i in 0 until it.length()) all.add(it.optString(i)) }
            return AchievementCond(
                metric = o.optString("metric", ""),
                op = o.optString("op", ">="),
                target = o.optDouble("target", 0.0),
                set = o.optString("set", ""),
                any = any,
                all = all
            )
        }
    }
}
