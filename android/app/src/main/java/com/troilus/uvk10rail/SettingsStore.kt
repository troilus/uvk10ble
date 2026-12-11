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

    private companion object {
        const val KEY_SHOW_RAW_ONLY = "show_raw_only"
    }
}
