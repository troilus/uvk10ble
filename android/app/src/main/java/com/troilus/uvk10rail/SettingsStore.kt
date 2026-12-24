package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** Small persisted UI preferences. */
class SettingsStore(context: Context) {

    private val prefs =
        context.getSharedPreferences("lbj_companion", Context.MODE_PRIVATE)

    private val _showRawOnly =
        MutableStateFlow(prefs.getBoolean(KEY_SHOW_RAW_ONLY, false))
    val showRawOnly: StateFlow<Boolean> = _showRawOnly

    fun setShowRawOnly(value: Boolean) {
        _showRawOnly.value = value
        prefs.edit().putBoolean(KEY_SHOW_RAW_ONLY, value).apply()
    }

    /** OpenRailwayMap rail-infrastructure overlay on the self-drawn map. */
    private val _railOverlay =
        MutableStateFlow(prefs.getBoolean(KEY_RAIL_OVERLAY, true))
    val railOverlay: StateFlow<Boolean> = _railOverlay

    fun setRailOverlay(value: Boolean) {
        _railOverlay.value = value
        prefs.edit().putBoolean(KEY_RAIL_OVERLAY, value).apply()
    }

    /** Receive/merge log under the record list; off by default. */
    private val _showDebug =
        MutableStateFlow(prefs.getBoolean(KEY_SHOW_DEBUG, false))
    val showDebug: StateFlow<Boolean> = _showDebug

    fun setShowDebug(value: Boolean) {
        _showDebug.value = value
        prefs.edit().putBoolean(KEY_SHOW_DEBUG, value).apply()
    }

    /** Train-number badge size on the map, in sp (8–20). */
    private val _mapLabelSizeSp =
        MutableStateFlow(prefs.getFloat(KEY_MAP_LABEL_SIZE, 13f))
    val mapLabelSizeSp: StateFlow<Float> = _mapLabelSizeSp

    fun setMapLabelSizeSp(value: Float) {
        val v = value.coerceIn(8f, 20f)
        _mapLabelSizeSp.value = v
        prefs.edit().putFloat(KEY_MAP_LABEL_SIZE, v).apply()
    }

    /** Base-map text multiplier (0.5–1.5).  1.0 is the density-correct size
     *  (Amap's baked-in street names at 256 dp). */
    private val _mapTextScale =
        MutableStateFlow(prefs.getFloat(KEY_MAP_TEXT_SCALE, 1f))
    val mapTextScale: StateFlow<Float> = _mapTextScale

    fun setMapTextScale(value: Float) {
        val v = (value * 20f).roundToInt() / 20f
        _mapTextScale.value = v.coerceIn(0.5f, 1.5f)
        prefs.edit().putFloat(KEY_MAP_TEXT_SCALE, _mapTextScale.value).apply()
    }

    /** System notifications for fully decoded reports; off by default. */
    private val _notifyEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_NOTIFY_ENABLED, false))
    val notifyEnabled: StateFlow<Boolean> = _notifyEnabled

    fun setNotifyEnabled(value: Boolean) {
        _notifyEnabled.value = value
        prefs.edit().putBoolean(KEY_NOTIFY_ENABLED, value).apply()
    }

    /** true = one alert per train per day; false = every complete report. */
    private val _notifyNewOnly =
        MutableStateFlow(prefs.getBoolean(KEY_NOTIFY_NEW_ONLY, true))
    val notifyNewOnly: StateFlow<Boolean> = _notifyNewOnly

    fun setNotifyNewOnly(value: Boolean) {
        _notifyNewOnly.value = value
        prefs.edit().putBoolean(KEY_NOTIFY_NEW_ONLY, value).apply()
    }

    /** 仅关键词提醒：只有车型 / 车次 / 车号命中关键词才推送。 */
    private val _notifyKeywordOnly =
        MutableStateFlow(prefs.getBoolean(KEY_NOTIFY_KEYWORD_ONLY, false))
    val notifyKeywordOnly: StateFlow<Boolean> = _notifyKeywordOnly

    fun setNotifyKeywordOnly(value: Boolean) {
        _notifyKeywordOnly.value = value
        prefs.edit().putBoolean(KEY_NOTIFY_KEYWORD_ONLY, value).apply()
    }

    private val _notifyKeywords = MutableStateFlow(loadNotifyKeywords())
    val notifyKeywords: StateFlow<List<NotifyKeyword>> = _notifyKeywords

    /** Adds one keyword; returns false for blank or duplicate (same field+text). */
    fun addNotifyKeyword(field: KeywordField, raw: String): Boolean {
        val text = raw.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty()) return false
        val kw = NotifyKeyword(field, text)
        val cur = _notifyKeywords.value
        if (cur.any { it.key == kw.key }) return false
        val next = cur + kw
        _notifyKeywords.value = next
        saveNotifyKeywords(next)
        return true
    }

    fun removeNotifyKeyword(kw: NotifyKeyword) {
        val next = _notifyKeywords.value.filterNot { it.key == kw.key }
        if (next.size == _notifyKeywords.value.size) return
        _notifyKeywords.value = next
        saveNotifyKeywords(next)
    }

    private fun loadNotifyKeywords(): List<NotifyKeyword> {
        val raw = prefs.getString(KEY_NOTIFY_KEYWORDS, "") ?: ""
        val out = ArrayList<NotifyKeyword>()
        for (line in raw.split('\n')) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val field = KeywordField.fromCode(line.substring(0, tab)) ?: continue
            val text = line.substring(tab + 1).trim()
            if (text.isEmpty()) continue
            val kw = NotifyKeyword(field, text)
            if (out.none { it.key == kw.key }) out.add(kw)
        }
        return out
    }

    private fun saveNotifyKeywords(list: List<NotifyKeyword>) {
        val raw = list.joinToString("\n") { it.kind.code + "\t" + it.text }
        prefs.edit().putString(KEY_NOTIFY_KEYWORDS, raw).apply()
    }

    /** 机型："" 未选择, "v1" = K5/K6 V1, "k1v3" = K1 / K5/K6 V3,
     *  "k10" = K10 Pro (receive only, no device-management tools yet).
     *  The writing tools (固件工具 / 频率编辑器 / 电台设置) refuse to run
     *  until a supported model is set, because every address and record
     *  layout depends on it. */
    private val _radioModel = MutableStateFlow(prefs.getString(KEY_RADIO_MODEL, "") ?: "")
    val radioModel: StateFlow<String> = _radioModel

    fun setRadioModel(value: String) {
        val v = if (value == "v1" || value == "k1v3" || value == "k10") value else ""
        _radioModel.value = v
        prefs.edit().putString(KEY_RADIO_MODEL, v).apply()
    }

    private companion object {
        const val KEY_SHOW_RAW_ONLY = "show_raw_only"
        const val KEY_RAIL_OVERLAY = "rail_overlay"
        const val KEY_SHOW_DEBUG = "show_debug"
        const val KEY_MAP_LABEL_SIZE = "map_label_size_sp"
        const val KEY_MAP_TEXT_SCALE = "map_text_scale"
        const val KEY_NOTIFY_ENABLED = "notify_enabled"
        const val KEY_NOTIFY_NEW_ONLY = "notify_new_only"
        const val KEY_NOTIFY_KEYWORD_ONLY = "notify_keyword_only"
        const val KEY_NOTIFY_KEYWORDS = "notify_keywords"
        const val KEY_RADIO_MODEL = "radio_model"
    }
}

/** Which record field a notification keyword is matched against. */
enum class KeywordField(val code: String, val label: String) {
    MODEL("model", "车型"),
    TRAIN("train", "车次"),
    LOCO("loco", "车号");

    companion object {
        fun fromCode(code: String): KeywordField? = entries.firstOrNull { it.code == code }
    }
}

/** One user-added keyword; [key] is the case-insensitive dedupe/remove key. */
data class NotifyKeyword(val kind: KeywordField, val text: String) {
    val key: String get() = kind.code + "\t" + text.uppercase(java.util.Locale.ROOT)
}
