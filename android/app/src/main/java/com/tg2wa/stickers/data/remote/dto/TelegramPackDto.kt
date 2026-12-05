package com.tg2wa.stickers.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TelegramPackDto(
    val name: String,
    val title: String,
    @SerialName("sticker_type") val stickerType: String = "regular",
    val stickers: List<TelegramStickerDto> = emptyList()
)

@Serializable
data class TelegramStickerDto(
    @SerialName("file_id") val fileId: String,
    @SerialName("file_unique_id") val fileUniqueId: String,
    val emoji: String = "😀",
    @SerialName("is_animated") val isAnimated: Boolean = false,
    @SerialName("is_video") val isVideo: Boolean = false,
    val width: Int = 512,
    val height: Int = 512
)

@Serializable
data class ProxyErrorDto(
    val error: String,
    val message: String? = null
)
