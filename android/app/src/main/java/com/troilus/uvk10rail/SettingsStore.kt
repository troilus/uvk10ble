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

    private companion object {
        const val KEY_SHOW_RAW_ONLY = "show_raw_only"
        const val KEY_RAIL_OVERLAY = "rail_overlay"
        const val KEY_SHOW_DEBUG = "show_debug"
    }
}
