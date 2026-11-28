package com.nur.quran.data.audio

import com.nur.quran.R

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Background per-chapter audio downloader (no Hilt — plain [CoroutineWorker]
 * with manually constructed [AudioDownloadManager]).
 *
 * One work per chapter: input is the chapter's verse keys (`"S:A"`) as a
 * StringArray (worst case ~286 keys ≈ 2KB, well under the 10KB InputData
 * limit). Network constraints are supplied by the enqueuer ([enqueue] /
 * [enqueueMushaf]); none are hardcoded here.
 *
 * Progress is reported two ways: the foreground notification via
 * [DownloadNotif] and WorkManager progress ([KEY_DONE]/[KEY_TOTAL]).
 */
class AudioDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ManagerEntryPoint {
        fun audioDownloadManager(): AudioDownloadManager
    }

    private fun resolveManager(): AudioDownloadManager = runCatching {
        EntryPointAccessors.fromApplication(applicationContext, ManagerEntryPoint::class.java)
            .audioDownloadManager()
    }.getOrElse { AudioDownloadManager(applicationContext) }

    private fun buildTitle(reciterId: Int, chapterId: Int, mushafIdx: Int, mushafTotal: Int): String {
        val base = com.nur.quran.i18n.AppLanguages.wrap(applicationContext)
            .getString(R.string.ui_surah_1_s_2_s_171307, chapterId, Reciters.nameOf(reciterId))
        return if (mushafTotal > 1 && mushafIdx in 1..mushafTotal) "$base ($mushafIdx/$mushafTotal)" else base
    }

    override suspend fun doWork(): Result {
        val reciterId = inputData.getInt(KEY_RECITER_ID, Reciters.DEFAULT_ID)
        val chapterId = inputData.getInt(KEY_CHAPTER_ID, -1)
        if (chapterId == -1) return Result.failure()
        val verseKeys = inputData.getStringArray(KEY_VERSE_KEYS)?.toList().orEmpty()
        if (verseKeys.isEmpty()) return Result.success()

        val mushafIdx = inputData.getInt(KEY_MUSHAF_INDEX, 0)
        val mushafTotal = inputData.getInt(KEY_MUSHAF_TOTAL, 0)
        val isMushaf = mushafTotal > 1
        val title = buildTitle(reciterId, chapterId, mushafIdx, mushafTotal)
        val notifId = notifId(reciterId, chapterId)
        val manager = resolveManager()

        return try {
            val initial: Notification = DownloadNotif.showProgress(
                applicationContext, notifId, title, 0, verseKeys.size,
                reciterId = reciterId, chapterId = chapterId, isMushaf = isMushaf
            )
            setForeground(toForegroundInfo(notifId, initial))

            var lastPostMs = 0L
            var lastBucket = -1
            val downloaded = manager.downloadMissingKeys(
                reciterId,
                verseKeys,
                chapterId
            ) { done, total ->
                val now = SystemClock.elapsedRealtime()
                val bucket = if (total > 0) (done * 10 / total) else 0
                val isEdge = done <= 1 || done >= total
                if (isEdge || bucket != lastBucket || now - lastPostMs >= 1_000) {
                    lastBucket = bucket
                    lastPostMs = now
                    val notification: Notification = DownloadNotif.showProgress(
                        applicationContext, notifId, title, done, total,
                        reciterId = reciterId, chapterId = chapterId, isMushaf = isMushaf
                    )
                    runCatching { setForegroundAsync(toForegroundInfo(notifId, notification)) }
                    setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                }
            }

            setProgress(workDataOf(KEY_DONE to downloaded, KEY_TOTAL to verseKeys.size))
            val allPresent = verseKeys.all { manager.isVerseDownloaded(reciterId, it) }
            val resultNotifId = notifId + RESULT_NOTIF_OFFSET
            if (allPresent) {
                if (!isMushaf || mushafIdx >= mushafTotal) {
                    val completeTitle = if (isMushaf) Reciters.nameOf(reciterId) else title
                    DownloadNotif.showComplete(applicationContext, resultNotifId, completeTitle)
                }
                Result.success(workDataOf(KEY_DONE to verseKeys.size, KEY_TOTAL to verseKeys.size))
            } else {
                DownloadNotif.showFailed(applicationContext, resultNotifId, title)
                Result.failure(workDataOf(KEY_DONE to downloaded, KEY_TOTAL to verseKeys.size))
            }
        } catch (e: CancellationException) {
            DownloadNotif.cancel(applicationContext, notifId)
            throw e
        } catch (e: IOException) {
            DownloadNotif.showFailed(applicationContext, notifId + RESULT_NOTIF_OFFSET, title)
            Result.retry()
        } catch (e: Exception) {
            DownloadNotif.showFailed(applicationContext, notifId + RESULT_NOTIF_OFFSET, title)
            Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val reciterId = inputData.getInt(KEY_RECITER_ID, Reciters.DEFAULT_ID)
        val chapterId = inputData.getInt(KEY_CHAPTER_ID, -1)
        val total = inputData.getStringArray(KEY_VERSE_KEYS)?.size ?: 0
        val mushafIdx = inputData.getInt(KEY_MUSHAF_INDEX, 0)
        val mushafTotal = inputData.getInt(KEY_MUSHAF_TOTAL, 0)
        val title = buildTitle(reciterId, chapterId, mushafIdx, mushafTotal)
        val notifId = notifId(reciterId, chapterId)
        val notification: Notification = DownloadNotif.showProgress(
            applicationContext, notifId, title, 0, total,
            reciterId = reciterId, chapterId = chapterId, isMushaf = mushafTotal > 1
        )
        return toForegroundInfo(notifId, notification)
    }

    private fun toForegroundInfo(notifId: Int, notification: Notification): ForegroundInfo {
        // Explicit DATA_SYNC type is REQUIRED on targetSdk 34: without it the
        // system throws InvalidForegroundServiceTypeException and kills the
        // app the moment a download starts. The matching declaration lives on
        // WorkManager's internal service via manifest merge (see AndroidManifest).
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notifId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    companion object {
        const val KEY_RECITER_ID = "reciterId"
        const val KEY_CHAPTER_ID = "chapterId"
        const val KEY_VERSE_KEYS = "verseKeys"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_MUSHAF_INDEX = "mushafIndex"
        const val KEY_MUSHAF_TOTAL = "mushafTotal"

        /** Unique-work name for one chapter. */
        fun workName(reciterId: Int, chapterId: Int): String = "audio-$reciterId-$chapterId"

        /** Unique-work name for a full-mushaf chain. */
        fun mushafWorkName(reciterId: Int): String = "audio-$reciterId-mushaf"

        /** Stable foreground notification id for a chapter. */
        fun notifId(reciterId: Int, chapterId: Int): Int = reciterId * 1000 + chapterId

        /** Separate id for completion/failure so WorkManager's STOP_FOREGROUND_REMOVE never wipes it. */
        private const val RESULT_NOTIF_OFFSET = 1_000_000

        /**
         * Enqueues a single-chapter download. Constraints come from [wifiOnly]
         * (unmetered) or plain connected; backoff is exponential, 10s; an
         * existing work for the same chapter is kept.
         */
        fun enqueue(
            context: Context,
            reciterId: Int,
            chapterId: Int,
            verseKeys: List<String>,
            wifiOnly: Boolean
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .build()
            val request = OneTimeWorkRequestBuilder<AudioDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_RECITER_ID to reciterId,
                        KEY_CHAPTER_ID to chapterId,
                        KEY_VERSE_KEYS to verseKeys.toTypedArray()
                    )
                )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .addTag(workName(reciterId, chapterId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                workName(reciterId, chapterId),
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        /** Cancels the chapter work (foreground notification cleanup is in the worker). */
        fun cancel(context: Context, reciterId: Int, chapterId: Int) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(reciterId, chapterId))
        }

        /**
         * Enqueues a full-mushaf download as a sequential continuation chain
         * (chapter order), one [AudioDownloadWorker] per entry of
         * [allVerseKeys]. KEEPs the existing chain if already enqueued.
         */
        fun enqueueMushaf(
            context: Context,
            reciterId: Int,
            allVerseKeys: Map<Int, List<String>>,
            wifiOnly: Boolean = NetworkPolicy.isWifiOnly(context)
        ) {
            val sorted = allVerseKeys.toSortedMap()
            if (sorted.isEmpty()) return
            val wm = WorkManager.getInstance(context)
            val totalChapters = sorted.size
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .build()
            val requests = sorted.entries.mapIndexed { idx, (chapterId, keys) ->
                OneTimeWorkRequestBuilder<AudioDownloadWorker>()
                    .setInputData(
                        workDataOf(
                            KEY_RECITER_ID to reciterId,
                            KEY_CHAPTER_ID to chapterId,
                            KEY_VERSE_KEYS to keys.toTypedArray(),
                            KEY_MUSHAF_INDEX to (idx + 1),
                            KEY_MUSHAF_TOTAL to totalChapters
                        )
                    )
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .addTag(workName(reciterId, chapterId))
                    .build()
            }
            var continuation =
                wm.beginUniqueWork(mushafWorkName(reciterId), ExistingWorkPolicy.KEEP, requests.first())
            requests.drop(1).forEach { continuation = continuation.then(it) }
            continuation.enqueue()
        }
    }
}
