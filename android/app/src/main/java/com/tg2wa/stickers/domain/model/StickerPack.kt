package com.tg2wa.stickers.domain.model

data class StickerItem(
    val id: Long = 0L,
    val imageFileName: String,
    val emojis: List<String>,
    val filePath: String
)

data class StickerPack(
    val identifier: String,
    val name: String,
    val publisher: String,
    val trayImageFile: String,
    val trayImagePath: String,
    val imageDataVersion: String,
    val avoidCache: Boolean,
    val animatedStickerPack: Boolean,
    val sourceTelegramName: String,
    val createdAt: Long,
    val stickers: List<StickerItem>,
    val isAddedToWhatsApp: Boolean = false
)
