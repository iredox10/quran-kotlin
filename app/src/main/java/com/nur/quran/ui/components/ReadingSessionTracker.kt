package com.nur.quran.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.nur.quran.data.db.MIN_READING_SESSION_SECONDS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tracks active foreground reading time for a reader screen/key.
 *
 * Pauses when the lifecycle leaves RESUMED (background / screen off) so idle
 * time is never counted, checkpoints every 30s while active so process kills
 * lose at most one window, and flushes remaining active seconds on dispose.
 */
@Composable
fun TrackReadingSession(
    key: Any?,
    onLogSession: (Int) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnLog by rememberUpdatedState(onLogSession)

    DisposableEffect(key, lifecycleOwner) {
        var activeStartMs: Long? = if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            SystemClock.elapsedRealtime()
        } else {
            null
        }
        var accumulatedMs = 0L
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        var checkpointJob: Job? = null

        fun flush(restartIfActive: Boolean) {
            val now = SystemClock.elapsedRealtime()
            val runningMs = activeStartMs?.let { (now - it).coerceAtLeast(0L) } ?: 0L
            val totalMs = accumulatedMs + runningMs
            val totalSec = totalMs / 1000L
            if (totalSec >= MIN_READING_SESSION_SECONDS) {
                accumulatedMs = totalMs % 1000L
                if (activeStartMs != null) {
                    activeStartMs = if (restartIfActive) now else null
                }
                latestOnLog(totalSec.toInt())
            } else if (!restartIfActive) {
                activeStartMs = null
            }
        }

        fun startCheckpointLoop() {
            if (checkpointJob?.isActive == true) return
            checkpointJob = scope.launch {
                while (true) {
                    delay(30_000L)
                    flush(restartIfActive = true)
                }
            }
        }

        if (activeStartMs != null) startCheckpointLoop()

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (activeStartMs == null) {
                        activeStartMs = SystemClock.elapsedRealtime()
                    }
                    startCheckpointLoop()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    checkpointJob?.cancel()
                    checkpointJob = null
                    val start = activeStartMs
                    if (start != null) {
                        accumulatedMs += (SystemClock.elapsedRealtime() - start).coerceAtLeast(0L)
                        activeStartMs = null
                    }
                    flush(restartIfActive = false)
                }
                else -> {}
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            checkpointJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
            flush(restartIfActive = false)
        }
    }
}
