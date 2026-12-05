package com.tg2wa.stickers.whatsapp

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.converter.WebpInspector
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.util.AppLog
import java.io.File

sealed interface WhatsAppExportResult {
    data object Added : WhatsAppExportResult
    data object Cancelled : WhatsAppExportResult
    data class ValidationError(val message: String) : WhatsAppExportResult
}

object WhatsAppExporter {
    const val ACTION_ENABLE_STICKER_PACK = "com.whatsapp.intent.action.ENABLE_STICKER_PACK"
    const val EXTRA_STICKER_PACK_ID = "sticker_pack_id"
    const val EXTRA_STICKER_PACK_AUTHORITY = "sticker_pack_authority"
    const val EXTRA_STICKER_PACK_NAME = "sticker_pack_name"
    const val EXTRA_VALIDATION_ERROR = "validation_error"

    fun authorityFor(context: Context): String {
        val pkgAuth = "${context.packageName}.stickercontentprovider"
        val buildAuth = "${BuildConfig.APPLICATION_ID}.stickercontentprovider"
        if (pkgAuth != buildAuth) {
            AppLog.w(
                StickerContentProvider.WA_LOG_TAG,
                "Authority mismatch: context.packageName=$pkgAuth vs BuildConfig=$buildAuth"
            )
        }
        return buildAuth
    }

    fun createExportIntent(
        context: Context,
        pack: StickerPack,
        targetPackage: String? = null
    ): Intent {
        val authority = authorityFor(context)
        logPackPreflight(pack)
        AppLog.d(
            StickerContentProvider.WA_LOG_TAG,
            "createExportIntent action=$ACTION_ENABLE_STICKER_PACK targetPkg=$targetPackage " +
                "packId=${pack.identifier} authority=$authority packName=${pack.name} " +
                "animated=${pack.animatedStickerPack} count=${pack.stickers.size} version=${pack.imageDataVersion}"
        )
        return Intent().apply {
            action = ACTION_ENABLE_STICKER_PACK
            putExtra(EXTRA_STICKER_PACK_ID, pack.identifier)
            putExtra(EXTRA_STICKER_PACK_AUTHORITY, authority)
            putExtra(EXTRA_STICKER_PACK_NAME, pack.name)
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage)
            }
        }
    }

    fun parseResult(resultCode: Int, data: Intent?): WhatsAppExportResult {
        val validationError = data?.getStringExtra(EXTRA_VALIDATION_ERROR)?.trim()
        val extraKeys = data?.extras?.keySet()?.joinToString(",")
        AppLog.d(
            StickerContentProvider.WA_LOG_TAG,
            "parseResult resultCode=$resultCode validationError=$validationError extraKeys=[$extraKeys]"
        )
        if (resultCode == Activity.RESULT_OK) {
            return WhatsAppExportResult.Added
        }
        return if (!validationError.isNullOrEmpty()) {
            WhatsAppExportResult.ValidationError(validationError)
        } else {
            WhatsAppExportResult.Cancelled
        }
    }

    private fun logPackPreflight(pack: StickerPack) {
        if (pack.trayImagePath.isBlank()) return
        val trayFile = File(pack.trayImagePath)
        if (trayFile.exists()) {
            val trayIssue = WhatsAppValidationSpec.validateTrayIcon(trayFile)
            if (trayIssue != null) {
                AppLog.w(
                    StickerContentProvider.WA_LOG_TAG,
                    "Preflight tray issue for ${pack.identifier}: $trayIssue"
                )
            }
        }
        for (sticker in pack.stickers) {
            val f = File(sticker.filePath)
            if (!f.exists()) continue
            val issue = if (pack.animatedStickerPack) {
                WhatsAppValidationSpec.validateAnimatedSticker(f)
            } else {
                WhatsAppValidationSpec.validateStaticSticker(f)
            }
            if (issue != null) {
                val info = WebpInspector.inspectWebp(f)
                AppLog.w(
                    StickerContentProvider.WA_LOG_TAG,
                    "Preflight sticker issue ${pack.identifier}/${sticker.imageFileName}: $issue (info=$info)"
                )
            }
        }
    }
}
