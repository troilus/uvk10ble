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

    /** 机型："" 未选择, "v1" = K5/K6 V1, "k1v3" = K1 / K5/K6 V3.
     *  The writing tools (固件工具 / 频率编辑器 / 电台设置) refuse to run
     *  until this is set, because every address and record layout depends on
     *  it. */
    private val _radioModel = MutableStateFlow(prefs.getString(KEY_RADIO_MODEL, "") ?: "")
    val radioModel: StateFlow<String> = _radioModel

    fun setRadioModel(value: String) {
        val v = if (value == "v1" || value == "k1v3") value else ""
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
        const val KEY_RADIO_MODEL = "radio_model"
    }
}
