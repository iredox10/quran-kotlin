package com.nur.quran.data.audio

import com.nur.quran.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.nur.quran.MainActivity

object DownloadNotif {
    const val CHANNEL_ID = "audio_downloads_v2"


    fun ensureChannel(context: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        ?: return@runCatching
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    com.nur.quran.i18n.AppLanguages.wrap(context).getString(R.string.ui_audio_downloads_716e48),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = com.nur.quran.i18n.AppLanguages.wrap(context).getString(R.string.ui_shows_audio_download_progress_3b6c55)
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    fun showProgress(
        context: Context,
        notifId: Int,
        title: String,
        done: Int,
        total: Int,
        reciterId: Int = -1,
        chapterId: Int = -1,
        isMushaf: Boolean = false
    ): Notification {
        runCatching { ensureChannel(context) }
        return runCatching {
            val baseText = com.nur.quran.i18n.AppLanguages.wrap(context)
                .getString(R.string.ui_1_s_2_s_ayahs_16b09d, done, total)
            val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
            val contentText = if (total > 0) "$baseText ($pct%)" else baseText
            val builder = newBuilder(context)
                .setContentTitle(title)
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setProgress(total, done, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openAppIntent(context, notifId))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            if (reciterId > 0) {
                val cancelLabel = com.nur.quran.i18n.AppLanguages.wrap(context)
                    .getString(R.string.ui_cancel_77dfd2)
                builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    cancelLabel,
                    cancelIntent(context, notifId, reciterId, chapterId, isMushaf)
                )
            }
            builder.build()
        }.getOrElse {
            runCatching {
                newBuilder(context)
                    .setContentTitle(title)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setOnlyAlertOnce(true)
                    .build()
            }.getOrElse { Notification() }
        }
    }

    fun showComplete(context: Context, notifId: Int, title: String) {
        runCatching {
            ensureChannel(context)
            val notification = newBuilder(context)
                .setContentTitle(title)
                .setContentText(com.nur.quran.i18n.AppLanguages.wrap(context).getString(R.string.ui_download_complete_95efb3))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(openAppIntent(context, notifId))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            manager(context)?.notify(notifId, notification)
        }
    }

    fun showFailed(context: Context, notifId: Int, title: String) {
        runCatching {
            ensureChannel(context)
            val notification = newBuilder(context)
                .setContentTitle(title)
                .setContentText(com.nur.quran.i18n.AppLanguages.wrap(context).getString(R.string.ui_download_failed_01125e))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentIntent(openAppIntent(context, notifId))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            manager(context)?.notify(notifId, notification)
        }
    }

    private fun openAppIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelIntent(
        context: Context,
        notifId: Int,
        reciterId: Int,
        chapterId: Int,
        isMushaf: Boolean
    ): PendingIntent {
        val intent = Intent(context, DownloadCancelReceiver::class.java).apply {
            action = DownloadCancelReceiver.ACTION_CANCEL
            putExtra(DownloadCancelReceiver.EXTRA_RECITER_ID, reciterId)
            putExtra(DownloadCancelReceiver.EXTRA_CHAPTER_ID, chapterId)
            putExtra(DownloadCancelReceiver.EXTRA_NOTIF_ID, notifId)
            putExtra(DownloadCancelReceiver.EXTRA_IS_MUSHAF, isMushaf)
        }
        return PendingIntent.getBroadcast(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun cancel(context: Context, notifId: Int) {
        runCatching {
            manager(context)?.cancel(notifId)
        }
    }

    private fun newBuilder(context: Context): Notification.Builder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
    }

    private fun manager(context: Context): NotificationManager? {
        return runCatching {
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        }.getOrNull()
    }
}
