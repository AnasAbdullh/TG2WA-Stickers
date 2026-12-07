package com.tg2wa.stickers.util

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import com.tg2wa.stickers.data.remote.ProxyApiClient

sealed interface IncomingShareAction {
    data class TelegramPack(val packName: String) : IncomingShareAction
    data class InvalidTelegramLink(val rawInput: String) : IncomingShareAction
    data class LocalMedia(val uris: List<Uri>) : IncomingShareAction
    data object None : IncomingShareAction
}

object ShareIntentParser {

    fun parse(intent: Intent?): IncomingShareAction {
        if (intent == null) return IncomingShareAction.None

        return when (intent.action) {
            Intent.ACTION_VIEW -> {
                val raw = intent.dataString?.trim().orEmpty()
                if (raw.isEmpty()) return IncomingShareAction.None
                val packName = ProxyApiClient.parseStrictPackLink(raw)
                if (packName != null) {
                    IncomingShareAction.TelegramPack(packName)
                } else {
                    IncomingShareAction.InvalidTelegramLink(raw)
                }
            }

            Intent.ACTION_SEND -> {
                val mediaUris = collectMediaUris(intent, multiple = false)
                if (mediaUris.isNotEmpty()) {
                    return IncomingShareAction.LocalMedia(mediaUris)
                }
                val rawText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                if (rawText.isEmpty()) return IncomingShareAction.None
                val packName = ProxyApiClient.parseStrictPackLink(rawText)
                if (packName != null) {
                    IncomingShareAction.TelegramPack(packName)
                } else {
                    IncomingShareAction.InvalidTelegramLink(rawText)
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val mediaUris = collectMediaUris(intent, multiple = true)
                if (mediaUris.isNotEmpty()) {
                    IncomingShareAction.LocalMedia(mediaUris)
                } else {
                    IncomingShareAction.None
                }
            }

            else -> IncomingShareAction.None
        }
    }

    private fun collectMediaUris(intent: Intent, multiple: Boolean): List<Uri> {
        val result = LinkedHashSet<Uri>()
        if (multiple) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.forEach { result.add(it) }
        } else {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.let { result.add(it) }
        }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { result.add(it) }
            }
        }
        return result.toList()
    }
}
