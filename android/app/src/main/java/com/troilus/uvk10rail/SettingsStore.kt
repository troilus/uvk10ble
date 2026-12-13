package com.troilus.uvk10rail

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    private companion object {
        const val KEY_SHOW_RAW_ONLY = "show_raw_only"
        const val KEY_RAIL_OVERLAY = "rail_overlay"
        const val KEY_SHOW_DEBUG = "show_debug"
        const val KEY_MAP_LABEL_SIZE = "map_label_size_sp"
        const val KEY_NOTIFY_ENABLED = "notify_enabled"
        const val KEY_NOTIFY_NEW_ONLY = "notify_new_only"
    }
}
