package com.tg2wa.stickers.domain.model

enum class StickerFormat(val isAnimated: Boolean, val extension: String) {
    STATIC_WEBP(isAnimated = false, extension = "webp"),
    VIDEO_WEBM(isAnimated = true, extension = "webm"),
    ANIMATED_TGS(isAnimated = true, extension = "tgs");

    companion object {
        fun fromTelegramFlags(isAnimated: Boolean, isVideo: Boolean): StickerFormat = when {
            isVideo -> VIDEO_WEBM
            isAnimated -> ANIMATED_TGS
            else -> STATIC_WEBP
        }
    }
}
