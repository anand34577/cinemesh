package com.cinemesh.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The handful of switches in Settings, kept on this phone. */
class AppPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _softwareDecoding = MutableStateFlow(prefs.getBoolean(KEY_SOFTWARE, false))

    /** Decode every film on the CPU: slower, but steady on phones whose hardware decoder misbehaves. */
    val softwareDecoding: StateFlow<Boolean> = _softwareDecoding.asStateFlow()

    private val _shareProgress = MutableStateFlow(prefs.getBoolean(KEY_SHARE_PROGRESS, true))

    /** Tell the friend whose film this is how far along you are. */
    val shareProgress: StateFlow<Boolean> = _shareProgress.asStateFlow()

    fun setSoftwareDecoding(on: Boolean) {
        prefs.edit().putBoolean(KEY_SOFTWARE, on).apply()
        _softwareDecoding.value = on
    }

    fun setShareProgress(on: Boolean) {
        prefs.edit().putBoolean(KEY_SHARE_PROGRESS, on).apply()
        _shareProgress.value = on
    }

    private companion object {
        const val KEY_SOFTWARE = "software_decoding"
        const val KEY_SHARE_PROGRESS = "share_progress"
    }
}
