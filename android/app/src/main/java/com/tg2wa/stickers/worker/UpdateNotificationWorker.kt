package com.tg2wa.stickers.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tg2wa.stickers.MainActivity
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.update.UpdateCheckOutcome
import java.util.Locale
import java.util.concurrent.TimeUnit

class UpdateNotificationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? TG2WAApplication ?: return Result.success()
        if (!canPostNotifications()) return Result.success()

        ensureChannel()
        val container = app.container

        // 1. Check for app updates (always notify once per new release tag)
        val outcome = container.updateChecker.checkForUpdates(ignoreIgnoredPreference = false)
        if (outcome is UpdateCheckOutcome.UpdateAvailable) {
            val tag = outcome.release.resolvedTagName
            if (!container.updateChecker.isUpdateNotified(tag) &&
                !container.updateChecker.isBannerDismissed(tag)
            ) {
                val isArabic = Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("ar")
                val title = if (isArabic) {
                    "تحديث جديد متوفر ($tag)"
                } else {
                    "New update available ($tag)"
                }
                val body = outcome.release.changelog
                    .lineSequence()
                    .firstOrNull { it.isNotBlank() }
                    ?: if (isArabic) "اضغط لفتح التطبيق وتحميل التحديث." else "Tap to open the app and download."

                postNotification(
                    notificationId = NOTIFICATION_ID_UPDATE,
                    title = title,
                    body = body
                )
                container.updateChecker.markUpdateNotified(tag)
            }
        }

        // 2. Check for developer notices (notify only if "notify": true)
        if (container.proxySettings.isDeveloperNoticesEnabled()) {
            val notice = container.remoteNoticeFetcher.fetchActiveNotice()
            if (notice != null && notice.notify && !container.remoteNoticeFetcher.isNoticeNotified(notice.id)) {
                val title = notice.localizedTitle()
                val body = notice.localizedBody()
                if (title.isNotBlank() || body.isNotBlank()) {
                    postNotification(
                        notificationId = NOTIFICATION_ID_NOTICE,
                        title = title.ifBlank { "TG2WA Stickers" },
                        body = body
                    )
                    container.remoteNoticeFetcher.markNoticeNotified(notice.id)
                }
            }
        }

        return Result.success()
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val isArabic = Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("ar")
            val channel = NotificationChannel(
                CHANNEL_ID,
                if (isArabic) "التحديثات والتنبيهات" else "Updates & Notices",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = if (isArabic) {
                    "إشعارات توفر التحديثات الجديدة ورسائل المطور المهمة"
                } else {
                    "Notifications for new app updates and important developer notices"
                }
            }
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun postNotification(notificationId: Int, title: String, body: String) {
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(notificationId, notification)
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "tg2wa_periodic_update_notice_check"
        private const val CHANNEL_ID = "tg2wa_updates_and_notices"
        private const val NOTIFICATION_ID_UPDATE = 4101
        private const val NOTIFICATION_ID_NOTICE = 4102

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<UpdateNotificationWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
