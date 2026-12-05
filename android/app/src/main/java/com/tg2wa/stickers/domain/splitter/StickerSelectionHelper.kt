package com.tg2wa.stickers.domain.splitter

object StickerSelectionHelper {
    const val MIN_SELECTED = PackSplitter.MIN_PACK_SIZE
    const val MAX_SELECTED = PackSplitter.MAX_PACK_SIZE

    sealed interface ToggleOutcome {
        data class Updated(val selectedIds: Set<Long>) : ToggleOutcome
        data object LimitReached : ToggleOutcome
    }

    fun toggle(currentSelectedIds: Set<Long>, targetId: Long): ToggleOutcome {
        return if (targetId in currentSelectedIds) {
            ToggleOutcome.Updated(currentSelectedIds - targetId)
        } else if (currentSelectedIds.size >= MAX_SELECTED) {
            ToggleOutcome.LimitReached
        } else {
            ToggleOutcome.Updated(currentSelectedIds + targetId)
        }
    }

    fun selectAllUpToLimit(orderedStickerIds: List<Long>): Set<Long> =
        orderedStickerIds.take(MAX_SELECTED).toSet()

    fun isExportAllowed(selectedCount: Int): Boolean =
        selectedCount in MIN_SELECTED..MAX_SELECTED
}
