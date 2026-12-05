package com.tg2wa.stickers.ui.detail

import android.app.Activity
import com.tg2wa.stickers.domain.model.StickerPack

sealed interface SequentialNextStep {
    data class AdvanceToNext(
        val nextPartIndex: Int,
        val nextPack: StickerPack,
        val addedPartNumber: Int,
        val nextPartNumber: Int,
        val totalParts: Int
    ) : SequentialNextStep

    data class AllCompleted(val totalParts: Int) : SequentialNextStep
    data object SingleAdded : SequentialNextStep
    data object StoppedOrCancelled : SequentialNextStep
}

object SequentialAddCoordinator {

    fun isVerifiedAdded(
        resultCode: Int,
        wasAlreadyAdded: Boolean,
        isNowWhitelisted: Boolean
    ): Boolean {
        if (resultCode == Activity.RESULT_OK) return true
        return !wasAlreadyAdded && isNowWhitelisted
    }

    fun resolveNextStep(
        parts: List<StickerPack>,
        currentIdentifier: String,
        verifiedAdded: Boolean,
        sequentialActive: Boolean,
        locallyAddedIds: Set<String> = emptySet()
    ): SequentialNextStep {
        if (!verifiedAdded) return SequentialNextStep.StoppedOrCancelled
        if (parts.size <= 1 || !sequentialActive) return SequentialNextStep.SingleAdded

        val addedIndex = parts.indexOfFirst { it.identifier == currentIdentifier }
        val effectivelyAdded = locallyAddedIds + currentIdentifier

        fun isUnadded(pack: StickerPack): Boolean =
            !pack.isAddedToWhatsApp && pack.identifier !in effectivelyAdded

        val forwardIndex = if (addedIndex >= 0) {
            ((addedIndex + 1) until parts.size).firstOrNull { isUnadded(parts[it]) }
        } else {
            null
        }
        val wrapIndex = forwardIndex ?: parts.indices.firstOrNull { isUnadded(parts[it]) }

        if (wrapIndex == null) {
            return SequentialNextStep.AllCompleted(parts.size)
        }

        val addedNumber = if (addedIndex >= 0) addedIndex + 1 else 1
        return SequentialNextStep.AdvanceToNext(
            nextPartIndex = wrapIndex,
            nextPack = parts[wrapIndex],
            addedPartNumber = addedNumber,
            nextPartNumber = wrapIndex + 1,
            totalParts = parts.size
        )
    }
}
