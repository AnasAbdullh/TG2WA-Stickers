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
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tg2wa.stickers.R
import com.tg2wa.stickers.SavedTelegramPackRecord
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.data.remote.InvalidStickerPackException
import com.tg2wa.stickers.domain.converter.ConversionSemaphore
import com.tg2wa.stickers.domain.converter.LocalMediaClassifier
import com.tg2wa.stickers.domain.converter.LocalMediaInput
import com.tg2wa.stickers.domain.converter.LocalMediaKind
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.util.formatLocalizedConversionWarning
import com.tg2wa.stickers.util.isNetworkAvailable
import com.tg2wa.stickers.util.resolveUserErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class PackConversionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val lastProgressUpdateMs = AtomicLong(0L)

    override suspend fun doWork(): Result {
        val ownerId = id.toString()
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                ConversionSemaphore.cancelOwner(ownerId)
            }
        }
        return try {
            val importMode = inputData.getString(KEY_IMPORT_MODE) ?: MODE_TELEGRAM
            if (importMode == MODE_LOCAL) {
                runLocalImportWork()
            } else {
                runTelegramImportWork()
            }
        } finally {
            cancelHook?.dispose()
        }
    }

    private suspend fun runTelegramImportWork(): Result {
        val rawInput = inputData.getString(KEY_PACK_INPUT)?.trim().orEmpty()
        if (rawInput.isEmpty()) {
            return Result.failure(workDataOf(KEY_ERROR to applicationContext.getString(R.string.invalid_pack_input)))
        }

        val app = applicationContext as TG2WAApplication
        val repository = app.container.repository
        val baseUrl = inputData.getString(KEY_PROXY_URL)?.trim().orEmpty()
            .ifEmpty { app.container.proxySettings.getCustomProxyBaseUrl().orEmpty() }
        val botToken = app.container.proxySettings.getCustomBotToken()
        CrashReportManager.recordDiagnostic("Worker start (mode=TELEGRAM)")
        if (!isNetworkAvailable(applicationContext)) {
            CrashReportManager.recordDiagnostic("Worker aborted (mode=TELEGRAM, offline)")
            return Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to applicationContext.getString(R.string.error_no_internet)
                )
            )
        }

        ensureNotificationChannel()
        val notificationId = workerNotificationId(id)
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

            val packDto = repository.fetchTelegramPack(rawInput, baseUrl, botToken)
            val totalStickers = packDto.stickers.size
            if (totalStickers == 0) {
                return Result.failure(
                    workDataOf(KEY_ERROR to applicationContext.getString(R.string.worker_empty_pack))
                )
            }
            val isEmojiPack = rawInput.contains("addemoji", ignoreCase = true) ||
                packDto.stickerType.equals("custom_emoji", ignoreCase = true)
            val canonicalUrl = if (isEmojiPack) {
                "https://t.me/addemoji/${packDto.name}"
            } else {
                "https://t.me/addstickers/${packDto.name}"
            }
            app.container.proxySettings.recordSavedTelegramPack(
                SavedTelegramPackRecord(
                    name = packDto.name,
                    title = packDto.title.ifBlank { packDto.name },
                    url = canonicalUrl,
                    stickerCount = totalStickers,
                    savedAt = System.currentTimeMillis(),
                    isEmojiPack = isEmojiPack
                )
            )
            val defaultPublisher = app.container.proxySettings.getEffectiveDefaultPublisher()

            val output = repository.importAndConvertPack(
                packDto = packDto,
                baseUrl = baseUrl,
                tempDir = tempDir,
                botToken = botToken,
                publisher = defaultPublisher,
                injectExifMetadata = true,
                ownerId = id.toString(),
                onDownloadProgress = { done, total ->
                    updateProgressThrottled(
                        force = done >= total,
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
                    updateProgressThrottled(
                        force = done >= total,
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
            CrashReportManager.recordDiagnostic("Worker complete (mode=TELEGRAM, parts=${output.packs.size})")
            Result.success(
                Data.Builder()
                    .putString(KEY_STAGE, ConversionStage.COMPLETED.name)
                    .putString(KEY_IMPORT_MODE, MODE_TELEGRAM)
                    .putString(KEY_PACK_NAME, packDto.name)
                    .putString(KEY_PACK_TITLE, packDto.title)
                    .putStringArray(KEY_CREATED_PACK_IDS, ids)
                    .apply {
                        formatLocalizedConversionWarning(
                            applicationContext,
                            output.skippedCount,
                            output.rejectedByTypeCount
                        )?.let { putString(KEY_WARNING, it) }
                    }
                    .build()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: InvalidStickerPackException) {
            CrashReportManager.recordDiagnostic("Worker aborted (mode=TELEGRAM, invalid_pack=${t.errorCode})")
            Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to applicationContext.getString(R.string.error_invalid_sticker_pack)
                )
            )
        } catch (t: Throwable) {
            CrashReportManager.recordDiagnostic("Worker failed (mode=TELEGRAM, error=${t.javaClass.simpleName})")
            if (CrashReportManager.isReportableError(t)) {
                app.container.crashReportManager.reportHandledError("PackConversionWorker.TELEGRAM", t)
            }
            Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to resolveTelegramErrorMessage(applicationContext, t)
                )
            )
        } finally {
            // Always remove temporary downloaded & frame files in cacheDir
            tempDir.deleteRecursively()
        }
    }

    private suspend fun runLocalImportWork(): Result {
        val localDirPath = inputData.getString(KEY_LOCAL_INPUT_DIR)?.trim().orEmpty()
        val sourceKey = inputData.getString(KEY_PACK_INPUT)?.trim().orEmpty()
            .ifEmpty { "custom_${System.currentTimeMillis()}" }
        val packTitle = inputData.getString(KEY_PACK_TITLE)?.trim().orEmpty()
            .ifEmpty { applicationContext.getString(R.string.local_pack_default_title) }

        val localDir = File(localDirPath)
        if (localDirPath.isEmpty() || !localDir.exists() || !localDir.isDirectory) {
            return Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to applicationContext.getString(R.string.local_no_supported_files)
                )
            )
        }

        val app = applicationContext as TG2WAApplication
        val repository = app.container.repository
        ensureNotificationChannel()
        val notificationId = workerNotificationId(id)
        cleanupStaleTempDirs()

        var completedSuccessfully = false
        var shouldCleanupLocalDir = true
        return try {
            val files = localDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
            val inputs = files.mapNotNull { file ->
                val kind = LocalMediaClassifier.classify(file)
                if (kind == LocalMediaKind.UNSUPPORTED) null else LocalMediaInput(file, kind)
            }
            if (inputs.isEmpty()) {
                return Result.failure(
                    workDataOf(
                        KEY_STAGE to ConversionStage.FAILED.name,
                        KEY_ERROR to applicationContext.getString(R.string.local_no_supported_files)
                    )
                )
            }

            val totalFiles = inputs.size
            val defaultPublisher = app.container.proxySettings.getEffectiveDefaultPublisher()
            CrashReportManager.recordDiagnostic("Worker start (mode=LOCAL, files=$totalFiles)")
            updateProgress(
                notificationId = notificationId,
                stage = ConversionStage.CONVERTING,
                packName = sourceKey,
                packTitle = packTitle,
                current = 0,
                total = totalFiles,
                message = applicationContext.getString(R.string.worker_converting, 0, totalFiles)
            )

            val output = repository.importAndConvertLocalFiles(
                sourceKey = sourceKey,
                packTitle = packTitle,
                localInputs = inputs,
                publisher = defaultPublisher,
                injectExifMetadata = true,
                ownerId = id.toString(),
                onConvertProgress = { done, total ->
                    updateProgressThrottled(
                        force = done >= total,
                        notificationId = notificationId,
                        stage = ConversionStage.CONVERTING,
                        packName = sourceKey,
                        packTitle = packTitle,
                        current = done,
                        total = total,
                        message = applicationContext.getString(R.string.worker_converting, done, total)
                    )
                },
                onValidating = {
                    updateProgress(
                        notificationId = notificationId,
                        stage = ConversionStage.VALIDATING,
                        packName = sourceKey,
                        packTitle = packTitle,
                        current = totalFiles,
                        total = totalFiles,
                        message = applicationContext.getString(R.string.worker_validating)
                    )
                }
            )

            val ids = Array<String?>(output.packs.size) { index ->
                output.packs[index].pack.identifier
            }
            CrashReportManager.recordDiagnostic("Worker complete (mode=LOCAL, parts=${output.packs.size})")
            completedSuccessfully = true
            Result.success(
                Data.Builder()
                    .putString(KEY_STAGE, ConversionStage.COMPLETED.name)
                    .putString(KEY_IMPORT_MODE, MODE_LOCAL)
                    .putString(KEY_PACK_NAME, sourceKey)
                    .putString(KEY_PACK_TITLE, packTitle)
                    .putStringArray(KEY_CREATED_PACK_IDS, ids)
                    .apply {
                        formatLocalizedConversionWarning(
                            applicationContext,
                            output.skippedCount,
                            output.rejectedByTypeCount
                        )?.let { putString(KEY_WARNING, it) }
                    }
                    .build()
            )
        } catch (ce: CancellationException) {
            shouldCleanupLocalDir = false
            throw ce
        } catch (t: Throwable) {
            CrashReportManager.recordDiagnostic("Worker failed (mode=LOCAL, error=${t.javaClass.simpleName})")
            if (CrashReportManager.isReportableError(t)) {
                app.container.crashReportManager.reportHandledError("PackConversionWorker.LOCAL", t)
            }
            Result.failure(
                workDataOf(
                    KEY_STAGE to ConversionStage.FAILED.name,
                    KEY_ERROR to resolveTelegramErrorMessage(applicationContext, t)
                )
            )
        } finally {
            val currentStopReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else null
            if (shouldDeleteLocalDirOnExit(
                    completedSuccessfully = completedSuccessfully,
                    shouldCleanupOnTerminalResult = shouldCleanupLocalDir,
                    isStopped = isStopped,
                    stopReason = currentStopReason,
                    sdkInt = Build.VERSION.SDK_INT
                )
            ) {
                localDir.deleteRecursively()
            }
        }
    }

    private suspend fun updateProgressThrottled(
        force: Boolean,
        notificationId: Int,
        stage: ConversionStage,
        packName: String,
        packTitle: String,
        current: Int,
        total: Int,
        message: String
    ) {
        val now = System.currentTimeMillis()
        val prev = lastProgressUpdateMs.get()
        if (!force && now - prev < PROGRESS_THROTTLE_MS) {
            return
        }
        if (force || lastProgressUpdateMs.compareAndSet(prev, now)) {
            if (force) {
                lastProgressUpdateMs.set(now)
            }
            updateProgress(
                notificationId = notificationId,
                stage = stage,
                packName = packName,
                packTitle = packTitle,
                current = current,
                total = total,
                message = message
            )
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
        cleanupStaleCacheDirs(
            cacheDir = applicationContext.cacheDir,
            filesDir = applicationContext.filesDir
        )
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
        const val TAG_TELEGRAM_IMPORT_ACTIVE = "tg_import_active"
        const val TAG_LOCAL_IMPORT_ACTIVE = "local_import_active"
        const val UNIQUE_CONVERSION_WORK_NAME = "tg2wa_conversion_queue"
        const val UNIQUE_LOCAL_CONVERSION_WORK_NAME = "tg2wa_local_conversion_queue"
        private const val TELEGRAM_WORK_PREFIX = "tg_import_"
        const val CHANNEL_ID = "tg2wa_conversion"
        const val NOTIFICATION_ID_BASE = 4100

        fun telegramWorkName(packName: String): String =
            "$TELEGRAM_WORK_PREFIX${packName.trim().lowercase(Locale.ROOT)}"

        internal fun resolveTelegramErrorMessage(context: Context, throwable: Throwable): String =
            resolveUserErrorMessage(context, throwable, R.string.worker_conversion_failed)

        internal fun workerNotificationId(workerId: UUID): Int =
            NOTIFICATION_ID_BASE + ((workerId.hashCode() and 0x7FFF_FFFF) % 100_000) + 1

        const val KEY_PACK_INPUT = "pack_input"
        const val KEY_PROXY_URL = "proxy_url"
        const val KEY_IMPORT_MODE = "import_mode"
        const val KEY_LOCAL_INPUT_DIR = "local_input_dir"
        const val MODE_TELEGRAM = "telegram"
        const val MODE_LOCAL = "local"
        private const val PROGRESS_THROTTLE_MS = 600L
        private const val STALE_TEMP_AGE_MS = 6 * 3600_000L

        private val STALE_CACHE_SUBDIRS = listOf(
            "converter_tmp",
            "tg_preview",
            "vault_scan_cache",
            "media_export_tmp"
        )

        internal fun shouldDeleteLocalDirOnExit(
            completedSuccessfully: Boolean,
            shouldCleanupOnTerminalResult: Boolean,
            isStopped: Boolean,
            stopReason: Int?,
            sdkInt: Int = Build.VERSION.SDK_INT
        ): Boolean {
            if (completedSuccessfully) return true
            val explicitUserCancel = sdkInt >= Build.VERSION_CODES.S &&
                stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
            if (explicitUserCancel) return true
            if (isStopped) return false
            return shouldCleanupOnTerminalResult
        }

        internal fun cleanupStaleCacheDirs(
            cacheDir: File,
            filesDir: File,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val cutoff = nowMs - STALE_TEMP_AGE_MS
            cacheDir.listFiles()?.forEach { child ->
                val isStaleRootEntry =
                    (child.isDirectory &&
                        (child.name.startsWith("tg_import_") || child.name.startsWith("local_import_"))) ||
                        child.name.startsWith("tray_pick_")
                if (isStaleRootEntry && child.lastModified() < cutoff) {
                    child.deleteRecursively()
                }
            }
            for (subDirName in STALE_CACHE_SUBDIRS) {
                File(cacheDir, subDirName).listFiles()?.forEach { child ->
                    if (child.lastModified() < cutoff) {
                        child.deleteRecursively()
                    }
                }
            }
            File(filesDir, "stickers").listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith(".staging_") && child.lastModified() < cutoff) {
                    child.deleteRecursively()
                }
            }
        }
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
