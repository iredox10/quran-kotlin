package com.nur.quran.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/**
 * Keeps the screen awake while this composable is attached and the user's
 * "keep_screen_on" reading preference is enabled. Works in both Activity
 * screens and full-screen Dialog readers.
 */
@Composable
fun KeepScreenOnWhileReading() {
    val context = LocalContext.current
    val view = LocalView.current
    val prefs = remember(context) {
        context.getSharedPreferences("hifdh_settings", Context.MODE_PRIVATE)
    }
    var enabled by remember(prefs) {
        mutableStateOf(prefs.getBoolean("keep_screen_on", false))
    }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "keep_screen_on") {
                enabled = prefs.getBoolean("keep_screen_on", false)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    DisposableEffect(view, enabled) {
        val previous = view.keepScreenOn
        if (enabled) {
            view.keepScreenOn = true
        }
        onDispose {
            view.keepScreenOn = previous
        }
    }
}
