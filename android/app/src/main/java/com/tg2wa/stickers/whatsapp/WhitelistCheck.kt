package com.tg2wa.stickers.whatsapp

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

data class WhatsAppTarget(
    val packageName: String,
    val isBusiness: Boolean,
    val isWhitelisted: Boolean
)

object WhitelistCheck {
    const val CONSUMER_WHATSAPP_PACKAGE_NAME = "com.whatsapp"
    const val SMB_WHATSAPP_PACKAGE_NAME = "com.whatsapp.w4b"

    private const val CONTENT_PROVIDER_SUFFIX = ".provider.sticker_whitelist_check"
    private const val QUERY_PATH = "is_whitelisted"
    private const val AUTHORITY_QUERY_PARAM = "authority"
    private const val IDENTIFIER_QUERY_PARAM = "identifier"

    fun isWhitelisted(context: Context, identifier: String): Boolean {
        val installedConsumer = isPackageInstalled(context, CONSUMER_WHATSAPP_PACKAGE_NAME)
        val installedBusiness = isPackageInstalled(context, SMB_WHATSAPP_PACKAGE_NAME)

        if (!installedConsumer && !installedBusiness) {
            return false
        }
        val consumerWhitelisted =
            installedConsumer && isWhitelistedFromProvider(context, identifier, CONSUMER_WHATSAPP_PACKAGE_NAME)
        val businessWhitelisted =
            installedBusiness && isWhitelistedFromProvider(context, identifier, SMB_WHATSAPP_PACKAGE_NAME)

        return consumerWhitelisted || businessWhitelisted
    }

    fun getAvailableTargets(context: Context, identifier: String): List<WhatsAppTarget> {
        val targets = mutableListOf<WhatsAppTarget>()
        if (isPackageInstalled(context, CONSUMER_WHATSAPP_PACKAGE_NAME)) {
            targets += WhatsAppTarget(
                packageName = CONSUMER_WHATSAPP_PACKAGE_NAME,
                isBusiness = false,
                isWhitelisted = isWhitelistedFromProvider(context, identifier, CONSUMER_WHATSAPP_PACKAGE_NAME)
            )
        }
        if (isPackageInstalled(context, SMB_WHATSAPP_PACKAGE_NAME)) {
            targets += WhatsAppTarget(
                packageName = SMB_WHATSAPP_PACKAGE_NAME,
                isBusiness = true,
                isWhitelisted = isWhitelistedFromProvider(context, identifier, SMB_WHATSAPP_PACKAGE_NAME)
            )
        }
        return targets
    }

    fun isWhatsAppInstalled(context: Context): Boolean =
        isPackageInstalled(context, CONSUMER_WHATSAPP_PACKAGE_NAME) ||
            isPackageInstalled(context, SMB_WHATSAPP_PACKAGE_NAME)

    private fun isWhitelistedFromProvider(
        context: Context,
        identifier: String,
        whatsappPackageName: String
    ): Boolean {
        val authority = "${context.packageName}.stickercontentprovider"
        val queryUri = Uri.Builder()
            .scheme("content")
            .authority("$whatsappPackageName$CONTENT_PROVIDER_SUFFIX")
            .appendPath(QUERY_PATH)
            .appendQueryParameter(AUTHORITY_QUERY_PARAM, authority)
            .appendQueryParameter(IDENTIFIER_QUERY_PARAM, identifier)
            .build()

        return runCatching {
            context.contentResolver.query(queryUri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val colIdx = cursor.getColumnIndex("result")
                    if (colIdx >= 0) cursor.getInt(colIdx) == 1 else false
                } else {
                    false
                }
            } ?: false
        }.getOrDefault(false)
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            appInfo.enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
