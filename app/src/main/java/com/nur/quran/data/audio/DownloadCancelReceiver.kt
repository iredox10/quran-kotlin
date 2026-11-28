package com.nur.quran.data.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Handles the "Cancel" action button on [DownloadNotif] progress notifications.
 */
class DownloadCancelReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface EntryPointBridge {
        fun audioDownloadManager(): AudioDownloadManager
    }

    override fun onReceive(context: Context, intent: Intent) {
        val reciterId = intent.getIntExtra(EXTRA_RECITER_ID, -1)
        val chapterId = intent.getIntExtra(EXTRA_CHAPTER_ID, -1)
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
        val isMushaf = intent.getBooleanExtra(EXTRA_IS_MUSHAF, false)

        if (notifId != -1) {
            DownloadNotif.cancel(context, notifId)
        }
        if (reciterId <= 0) return

        val wm = WorkManager.getInstance(context)
        if (isMushaf) {
            wm.cancelUniqueWork(AudioDownloadWorker.mushafWorkName(reciterId))
        }
        if (chapterId > 0) {
            AudioDownloadWorker.cancel(context, reciterId, chapterId)
        }
        runCatching {
            val mgr = EntryPointAccessors.fromApplication(
                context.applicationContext,
                EntryPointBridge::class.java
            ).audioDownloadManager()
            if (chapterId > 0) {
                mgr.cancelDownload(reciterId, chapterId)
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "com.nur.quran.ACTION_CANCEL_AUDIO_DOWNLOAD"
        const val EXTRA_RECITER_ID = "reciterId"
        const val EXTRA_CHAPTER_ID = "chapterId"
        const val EXTRA_NOTIF_ID = "notifId"
        const val EXTRA_IS_MUSHAF = "isMushaf"
    }
}
