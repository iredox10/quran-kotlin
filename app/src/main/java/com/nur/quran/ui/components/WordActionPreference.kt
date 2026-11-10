package com.nur.quran.ui.components

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun rememberWordAction(): String {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("hifdh_settings", 0) }
    var action by remember(prefs) { mutableStateOf(prefs.getString("word_tap_behavior", "tajweed") ?: "tajweed") }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "word_tap_behavior") action = prefs.getString(key, "tajweed") ?: "tajweed"
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return action
}
