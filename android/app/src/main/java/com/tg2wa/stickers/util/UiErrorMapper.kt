package com.tg2wa.stickers.util

import android.content.Context
import androidx.annotation.StringRes
import com.tg2wa.stickers.R
import com.tg2wa.stickers.data.remote.InvalidStickerPackException
import com.tg2wa.stickers.data.remote.ProxyApiException
import com.tg2wa.stickers.domain.converter.ConversionException
import com.tg2wa.stickers.domain.converter.ConversionFailureReason

/**
 * Maps known domain, validation, and network exceptions to localized user-facing strings.
 * Raw exception messages (`throwable.message`) are intentionally never surfaced to the UI.
 */
internal fun resolveUserErrorMessage(
    context: Context,
    throwable: Throwable?,
    @StringRes fallbackResId: Int = R.string.worker_conversion_failed
): String = resolveSpecificErrorMessage(context, throwable) ?: context.getString(fallbackResId)

internal fun resolveResignErrorMessage(context: Context, throwable: Throwable?): String {
    val specific = resolveSpecificErrorMessage(context, throwable)
    return if (specific != null) {
        context.getString(R.string.resign_pack_failed, specific)
    } else {
        context.getString(R.string.resign_pack_failed_generic)
    }
}

internal fun resolveSpecificErrorMessage(context: Context, throwable: Throwable?): String? {
    if (throwable == null) return null

    val chain = generateSequence(throwable) { it.cause }.take(12).toList()

    chain.filterIsInstance<ConversionException>().firstOrNull()?.let { conv ->
        val resId = when (conv.reason) {
            ConversionFailureReason.NO_CONVERTIBLE_TELEGRAM_STICKERS ->
                R.string.error_no_convertible_telegram_stickers
            ConversionFailureReason.NO_CONVERTIBLE_LOCAL_FILES ->
                R.string.error_no_convertible_local_files
            ConversionFailureReason.MIN_STICKERS_SAME_TYPE ->
                R.string.error_pack_min_stickers_same_type
            ConversionFailureReason.FEWER_THAN_THREE_COMPLIANT ->
                R.string.error_pack_fewer_than_three_compliant
        }
        return context.getString(resId)
    }

    if (chain.any { it is InvalidStickerPackException }) {
        return context.getString(R.string.error_invalid_sticker_pack)
    }

    if (isNetworkConnectivityException(throwable)) {
        return context.getString(R.string.error_no_internet)
    }

    chain.filterIsInstance<ProxyApiException>().firstOrNull()?.let { apiEx ->
        val resId = if (apiEx.errorCode == "INVALID_PACK_NAME") {
            R.string.invalid_pack_input
        } else {
            R.string.error_telegram_fetch_failed
        }
        return context.getString(resId)
    }

    return null
}

internal fun formatLocalizedConversionWarning(
    context: Context,
    skippedCount: Int,
    rejectedByTypeCount: Int
): String? {
    val parts = buildList {
        if (skippedCount > 0) {
            add(context.getString(R.string.warning_items_skipped, skippedCount))
        }
        if (rejectedByTypeCount > 0) {
            add(context.getString(R.string.warning_items_excluded_min_pack, rejectedByTypeCount))
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
}
