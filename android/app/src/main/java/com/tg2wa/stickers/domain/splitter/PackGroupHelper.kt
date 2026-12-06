package com.tg2wa.stickers.domain.splitter

import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.domain.model.PackActionMode
import com.tg2wa.stickers.domain.model.StickerPack

data class PackGroupUiModel(
    val groupKey: String,
    val baseTitle: String,
    val publisher: String,
    val parts: List<StickerPack>,
    val primaryPart: StickerPack,
    val firstUnaddedPart: StickerPack?,
    val totalSelectedStickers: Int,
    val addedCount: Int,
    val isMultiPart: Boolean,
    val hasAnimated: Boolean,
    val hasStatic: Boolean,
    val hasPendingChanges: Boolean = false
) {
    val allAdded: Boolean
        get() = parts.isNotEmpty() && addedCount == parts.size

    val actionMode: PackActionMode
        get() = when {
            !allAdded -> PackActionMode.ADD
            hasPendingChanges -> PackActionMode.UPDATE
            else -> PackActionMode.OPEN
        }

    val targetDetailPackId: String
        get() = (firstUnaddedPart ?: primaryPart).identifier
}

object PackGroupHelper {

    private val PART_NUMBER_ID_REGEX = Regex("""^(.*?)(?:_p(\d+))$""")
    private val TRAILING_PART_TITLE_REGEX = Regex("""\s*\((?:(?:Animated|Static)\s+)?\d+/\d+\)\s*$""")
    private val TRAILING_TYPE_ONLY_REGEX = Regex("""\s*\((?:Animated|Static)\)\s*$""")
    private val TRAILING_MINIMAL_PART_REGEX = Regex("""\s+\d+/\d+\s*$""")

    fun sortParts(parts: List<StickerPack>): List<StickerPack> {
        return parts.sortedWith(
            compareBy<StickerPack>(
                { !it.animatedStickerPack },
                { extractPartIndex(it.identifier) },
                { it.createdAt },
                { it.identifier }
            )
        )
    }

    fun sortPackEntities(parts: List<StickerPackEntity>): List<StickerPackEntity> {
        return parts.sortedWith(
            compareBy<StickerPackEntity>(
                { !it.animatedStickerPack },
                { extractPartIndex(it.identifier) },
                { it.createdAt },
                { it.identifier }
            )
        )
    }

    fun extractPartIndex(identifier: String): Int {
        val match = PART_NUMBER_ID_REGEX.matchEntire(identifier)
        return match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 1
    }

    fun extractBaseTitle(partTitle: String): String {
        val cleaned = partTitle.trim()
        val withoutParen = TRAILING_PART_TITLE_REGEX.replace(cleaned, "").trim()
        val withoutType = TRAILING_TYPE_ONLY_REGEX.replace(withoutParen, "").trim()
        val withoutMinimal = TRAILING_MINIMAL_PART_REGEX.replace(withoutType, "").trim()
        return withoutMinimal.ifEmpty { cleaned }
    }

    fun applyBaseTitleToSibling(existingSiblingTitle: String, newBaseTitle: String): String {
        @Suppress("UNUSED_PARAMETER")
        val unused = existingSiblingTitle
        return extractBaseTitle(newBaseTitle)
            .ifEmpty { newBaseTitle.trim() }
            .take(PackSplitter.MAX_IDENTIFIER_LENGTH)
    }

    fun formatExportPackName(baseName: String, partIndex: Int, totalParts: Int): String {
        val cleanBase = extractBaseTitle(baseName).ifEmpty { baseName.trim() }
        if (totalParts <= 1) return cleanBase.take(PackSplitter.MAX_IDENTIFIER_LENGTH)
        val suffix = " $partIndex/$totalParts"
        val maxBaseLen = (PackSplitter.MAX_IDENTIFIER_LENGTH - suffix.length).coerceAtLeast(1)
        return cleanBase.take(maxBaseLen) + suffix
    }

    fun groupPacks(packs: List<StickerPack>): List<PackGroupUiModel> {
        if (packs.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<StickerPack>>()
        for (pack in packs) {
            val key = pack.sourceTelegramName.ifBlank { pack.identifier }
            grouped.getOrPut(key) { mutableListOf() }.add(pack)
        }

        return grouped.entries.map { (key, rawParts) ->
            val sortedParts = sortParts(rawParts)
            val primary = sortedParts.first()
            val firstUnadded = sortedParts.firstOrNull { !it.isAddedToWhatsApp }
            val addedCount = sortedParts.count { it.isAddedToWhatsApp }
            val totalSelected = sortedParts.sumOf { it.displayStickerCount }
            val hasAnimated = sortedParts.any { it.animatedStickerPack }
            val hasStatic = sortedParts.any { !it.animatedStickerPack }
            val hasPendingChanges = sortedParts.any { it.isAddedToWhatsApp && it.hasPendingChanges }

            PackGroupUiModel(
                groupKey = key,
                baseTitle = extractBaseTitle(primary.name),
                publisher = primary.publisher,
                parts = sortedParts,
                primaryPart = primary,
                firstUnaddedPart = firstUnadded,
                totalSelectedStickers = totalSelected,
                addedCount = addedCount,
                isMultiPart = sortedParts.size > 1,
                hasAnimated = hasAnimated,
                hasStatic = hasStatic,
                hasPendingChanges = hasPendingChanges
            )
        }
    }

    fun filterGroups(groups: List<PackGroupUiModel>, query: String): List<PackGroupUiModel> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return groups
        return groups.filter { group ->
            group.baseTitle.contains(trimmed, ignoreCase = true) ||
                group.publisher.contains(trimmed, ignoreCase = true) ||
                group.parts.any { it.name.contains(trimmed, ignoreCase = true) }
        }
    }
}
