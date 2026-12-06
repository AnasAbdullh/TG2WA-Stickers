package com.tg2wa.stickers.domain.model

data class StickerItem(
    val id: Long = 0L,
    val imageFileName: String,
    val emojis: List<String>,
    val filePath: String,
    val isSelected: Boolean = true
)

enum class PackActionMode {
    ADD,
    OPEN,
    UPDATE
}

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
    val isAddedToWhatsApp: Boolean = false,
    val hasPendingChanges: Boolean = false,
    val selectedStickerCount: Int = stickers.count { it.isSelected },
    val totalStickerCount: Int = stickers.size
) {
    val displayStickerCount: Int
        get() = when {
            selectedStickerCount > 0 -> selectedStickerCount
            stickers.isNotEmpty() && stickers.all { it.isSelected } -> stickers.size
            else -> selectedStickerCount
        }

    val actionMode: PackActionMode
        get() = when {
            !isAddedToWhatsApp -> PackActionMode.ADD
            hasPendingChanges -> PackActionMode.UPDATE
            else -> PackActionMode.OPEN
        }
}
