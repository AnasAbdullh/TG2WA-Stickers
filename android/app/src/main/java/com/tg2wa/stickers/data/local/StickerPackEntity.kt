package com.tg2wa.stickers.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sticker_packs")
data class StickerPackEntity(
    @PrimaryKey val identifier: String,
    val name: String,
    val publisher: String,
    val trayImageFile: String,
    val imageDataVersion: String = "1",
    val avoidCache: Boolean = false,
    val animatedStickerPack: Boolean,
    val sourceTelegramName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val hasPendingChanges: Boolean = false
)
