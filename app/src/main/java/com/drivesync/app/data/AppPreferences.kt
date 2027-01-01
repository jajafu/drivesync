package com.drivesync.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _ignoreHiddenFiles = MutableStateFlow(
        prefs.getBoolean(KEY_IGNORE_HIDDEN_FILES, true)
    )
    val ignoreHiddenFiles: StateFlow<Boolean> = _ignoreHiddenFiles.asStateFlow()

    fun isIgnoreHiddenFiles(): Boolean = _ignoreHiddenFiles.value

    fun setIgnoreHiddenFiles(ignore: Boolean) {
        prefs.edit().putBoolean(KEY_IGNORE_HIDDEN_FILES, ignore).apply()
        _ignoreHiddenFiles.value = ignore
    }

    companion object {
        private const val PREFS_NAME = "drivesync_preferences"
        private const val KEY_IGNORE_HIDDEN_FILES = "ignore_hidden_files"
    }
}
