package com.tg2wa.stickers.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.domain.model.ConversionStage
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.UUID

class PackConversionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val rawInput = inputData.getString(KEY_PACK_INPUT)?.trim().orEmpty()
        if (rawInput.isEmpty()) {
            return Result.failure(workDataOf(KEY_ERROR to applicationContext.getString(R.string.invalid_pack_input)))
        }

        val app = applicationContext as TG2WAApplication
        val repository = app.container.repository
        val baseUrl = inputData.getString(KEY_PROXY_URL)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: app.container.proxySettings.getProxyBaseUrl()

        ensureNotificationChannel()
        val notificationId = NOTIFICATION_ID_BASE + (id.hashCode() and 0x0FFF)
        runCatching {
            setForeground(
                createForegroundInfo(
                    notificationId,
                    applicationContext.getString(R.string.worker_fetching_initial),
                    0,
                    0
                )
            )
        }

        val tempDir = File(applicationContext.cacheDir, "tg_import_${UUID.randomUUID()}").apply {
            mkdirs()
        }
        cleanupStaleTempDirs()

        return try {
            updateProgress(
                notificationId = notificationId,
                stage = ConversionStage.FETCHING_METADATA,
                packName = rawInput,
                packTitle = rawInput,
                current = 0,
                total = 0,
                message = applicationContext.getString(R.string.worker_fetching_info)
            )

            val packDto = repository.fetchTelegramPack(rawInput, baseUrl)
            val totalStickers = packDto.stickers.size
            if (totalStickers == 0) {
                return Result.failure(
                    workDataOf(KEY_ERROR to applicationContext.getString(R.string.worker_empty_pack))
                )
            }

            val output = repository.importAndConvertPack(
                packDto = packDto,
                baseUrl = baseUrl,
                tempDir = tempDir,
                onDownloadProgress = { done, total ->
                    updateProgress(
                        notificationId = notificationId,
                        stage = ConversionStage.DOWNLOADING,
                        packName = packDto.name,
                        packTitle = packDto.title,
                        current = done,
                        total = total,
                        message = applicationContext.getString(R.string.worker_downloading, done, total)
                    )
                },
                onConvertProgress = { done, total ->
                    updateProgress(
                        notificationId = notificationId,
                        stage = ConversionStage.CONVERTING,
                        packName = packDto.name,
                        packTitle = packDto.title,
                        current = done,
                        total = total,
                        message = applicationContext.getString(R.string.worker_converting, done, total)
                    )
                },
                onValidating = {
                    updateProgress(
                        notificationId = notificationId,
                        stage = ConversionStage.VALIDATING,
                        packName = packDto.name,
                        packTitle = packDto.title,
                        current = totalStickers,
                        total = totalStickers,
                        message = applicationContext.getString(R.string.worker_validating)
                    )
                }
            )

            val ids = Array<String?>(output.packs.size) { index ->
                output.packs[index].pack.identifier
            }
            Result.success(
                Data.Builder()
                    .putString(KEY_STAGE, ConversionStage.COMPLETED.name)
                    .putString(KEY_PACK_NAME, packDto.name)
                    .putString(KEY_PACK_TITLE, packDto.title)
                    .putStringArray(KEY_CREATED_PACK_IDS, ids)
                    .apply {
                        output.warningMessage?.let { putString(KEY_WARNING, it) }
                    }
                    .build()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to (t.message ?: applicationContext.getString(R.string.worker_conversion_failed))
                )
            )
        } finally {
            // Always remove temporary downloaded & frame files in cacheDir
            tempDir.deleteRecursively()
        }
    }

    private suspend fun updateProgress(
        notificationId: Int,
        stage: ConversionStage,
        packName: String,
        packTitle: String,
        current: Int,
        total: Int,
        message: String
    ) {
        setProgress(
            workDataOf(
                KEY_STAGE to stage.name,
                KEY_PACK_NAME to packName,
                KEY_PACK_TITLE to packTitle,
                KEY_CURRENT to current,
                KEY_TOTAL to total,
                KEY_MESSAGE to message
            )
        )
        runCatching {
            setForeground(createForegroundInfo(notificationId, message, current, total))
        }
    }

    private fun createForegroundInfo(
        notificationId: Int,
        message: String,
        current: Int,
        total: Int
    ): ForegroundInfo {
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(applicationContext.getString(R.string.worker_notif_title))
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (total > 0) {
            builder.setProgress(total, current.coerceIn(0, total), false)
        } else {
            builder.setProgress(0, 0, true)
        }

        val notification = builder.build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun cleanupStaleTempDirs() {
        val cutoff = System.currentTimeMillis() - 6 * 3600_000L
        applicationContext.cacheDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.startsWith("tg_import_") && child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
        File(applicationContext.cacheDir, "converter_tmp").listFiles()?.forEach { child ->
            if (child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
        File(applicationContext.filesDir, "stickers").listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.startsWith(".staging_") && child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
    }

    private fun ensureNotificationChannel() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.worker_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = applicationContext.getString(R.string.worker_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val TAG_CONVERSION = "tg2wa_conversion"
        const val CHANNEL_ID = "tg2wa_conversion"
        const val NOTIFICATION_ID_BASE = 4100

        const val KEY_PACK_INPUT = "pack_input"
        const val KEY_PROXY_URL = "proxy_url"
        const val KEY_STAGE = "stage"
        const val KEY_PACK_NAME = "pack_name"
        const val KEY_PACK_TITLE = "pack_title"
        const val KEY_CURRENT = "current"
        const val KEY_TOTAL = "total"
        const val KEY_MESSAGE = "message"
        const val KEY_CREATED_PACK_IDS = "created_pack_ids"
        const val KEY_WARNING = "warning"
        const val KEY_ERROR = "error"
    }
}
