package com.subtitleedit.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.subtitleedit.AutoTranslateActivity
import com.subtitleedit.AutoTranslateViewModel
import com.subtitleedit.R
import com.subtitleedit.SubtitleEditApplication
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class AiSubtitleWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo("正在处理 AI 字幕")

    override suspend fun doWork(): Result {
        val application = applicationContext as? SubtitleEditApplication
            ?: return Result.failure()
        val targetSessionId = inputData.getString(KEY_TARGET_SESSION_ID)
        val pending = application.dependencies.autoTranslateQueue.snapshot()
        if (!pending.workRunning && pending.files.none { it.sessionId == targetSessionId && it.status == "PAUSED" }) {
            return Result.success()
        }
        val viewModel = AutoTranslateViewModel(application, observeQueue = false)
        setForeground(getForegroundInfo())
        return coroutineScope {
            val progressReporter = launch {
                reportProgress()
            }
            try {
                viewModel.runPersistedQueueForWork(targetSessionId)
                Result.success()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                Result.failure()
            } finally {
                progressReporter.cancel()
            }
        }
    }

    private suspend fun reportProgress() {
        val queue = (applicationContext as SubtitleEditApplication).dependencies.autoTranslateQueue
        while (currentCoroutineContext().isActive) {
            val active = queue.snapshot().files.filter { it.status == "RUNNING" }
            val message = if (active.size > 1) {
                applicationContext.getString(R.string.auto_translate_notification_multiple_files, active.size)
            } else active.firstOrNull()?.message?.takeIf(String::isNotBlank) ?: "正在处理 AI 字幕"
            val current = active.sumOf { it.processedLines.toLong() }
            val total = if (active.any { it.totalLines <= 0 }) -1L else active.sumOf { it.totalLines.toLong() }
            setProgress(workDataOf(
                KEY_MESSAGE to message,
                KEY_CURRENT to current,
                KEY_TOTAL to total
            ))
            setForegroundAsync(createForegroundInfo(message, current, total))
            delay(PROGRESS_POLL_INTERVAL_MS)
        }
    }

    private fun createForegroundInfo(message: String, current: Long = 0, total: Long = -1): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "AI 字幕任务", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("TsumugiSub")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(
                100,
                if (total > 0) ((current * 100L) / total).coerceIn(0L, 100L).toInt() else 0,
                total <= 0
            )
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(
                PendingIntent.getActivity(
                    applicationContext,
                    id.hashCode(),
                    Intent(applicationContext, AutoTranslateActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "暂停",
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
            )
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id.hashCode(), notification)
        }
    }

    companion object {
        const val TAG_AI_SUBTITLE = "ai-subtitle"
        const val KEY_TARGET_SESSION_ID = "target_session_id"
        private const val KEY_MESSAGE = "message"
        private const val KEY_CURRENT = "current"
        private const val KEY_TOTAL = "total"
        private const val PROGRESS_POLL_INTERVAL_MS = 250L
        private const val CHANNEL_ID = "ai-subtitle-tasks"
    }
}
