package com.tg2wa.stickers.domain.splitter

enum class SplitRejectionReason {
    TOO_FEW_STICKERS
}

data class SplitCandidate<T>(
    val isAnimated: Boolean,
    val payload: T,
    val promotedFromStatic: Boolean = false
)

data class SplitPackChunk<T>(
    val identifier: String,
    val name: String,
    val animatedStickerPack: Boolean,
    val items: List<SplitCandidate<T>>
)

data class RejectedBucket<T>(
    val animatedStickerPack: Boolean,
    val items: List<SplitCandidate<T>>,
    val reason: SplitRejectionReason
)

data class PackSplitResult<T>(
    val chunks: List<SplitPackChunk<T>>,
    val rejected: List<RejectedBucket<T>>
)

object PackSplitter {
    const val MIN_PACK_SIZE = 3
    const val MAX_PACK_SIZE = 30
    const val MAX_IDENTIFIER_LENGTH = 128

    fun <T> split(
        tgName: String,
        tgTitle: String,
        items: List<SplitCandidate<T>>,
        promoteMinorStaticToAnimated: Boolean = true
    ): PackSplitResult<T> {
        if (items.isEmpty()) {
            return PackSplitResult(emptyList(), emptyList())
        }

        val rawAnimated = items.filter { it.isAnimated }.toMutableList()
        val rawStatic = items.filter { !it.isAnimated }.toMutableList()

        if (promoteMinorStaticToAnimated && rawAnimated.isNotEmpty() && rawStatic.size in 1..2) {
            rawAnimated.addAll(
                rawStatic.map { it.copy(isAnimated = true, promotedFromStatic = true) }
            )
            rawStatic.clear()
        }

        val animatedChunks = chunkList(rawAnimated)
        val staticChunks = chunkList(rawStatic)

        val rejected = mutableListOf<RejectedBucket<T>>()
        if (rawAnimated.isNotEmpty() && animatedChunks.isEmpty()) {
            rejected += RejectedBucket(
                animatedStickerPack = true,
                items = rawAnimated,
                reason = SplitRejectionReason.TOO_FEW_STICKERS
            )
        }
        if (rawStatic.isNotEmpty() && staticChunks.isEmpty()) {
            rejected += RejectedBucket(
                animatedStickerPack = false,
                items = rawStatic,
                reason = SplitRejectionReason.TOO_FEW_STICKERS
            )
        }

        val hasBothBuckets = animatedChunks.isNotEmpty() && staticChunks.isNotEmpty()
        val baseId = sanitizeIdentifier(tgName)
        val cleanTitle = tgTitle.trim().ifEmpty { baseId }

        val resultChunks = mutableListOf<SplitPackChunk<T>>()
        resultChunks += buildNamedChunks(
            baseId = baseId,
            baseTitle = cleanTitle,
            isAnimated = true,
            chunks = animatedChunks,
            includeTypeSuffix = hasBothBuckets
        )
        resultChunks += buildNamedChunks(
            baseId = baseId,
            baseTitle = cleanTitle,
            isAnimated = false,
            chunks = staticChunks,
            includeTypeSuffix = hasBothBuckets
        )

        return PackSplitResult(chunks = resultChunks, rejected = rejected)
    }

    internal fun <T> chunkList(list: List<SplitCandidate<T>>): List<List<SplitCandidate<T>>> {
        if (list.size < MIN_PACK_SIZE) return emptyList()
        if (list.size <= MAX_PACK_SIZE) return listOf(list.toList())

        val chunks = list.chunked(MAX_PACK_SIZE).map { it.toMutableList() }.toMutableList()
        val last = chunks.last()
        if (last.size < MIN_PACK_SIZE && chunks.size >= 2) {
            val prev = chunks[chunks.size - 2]
            val needed = MIN_PACK_SIZE - last.size
            val moved = prev.takeLast(needed)
            repeat(needed) { prev.removeAt(prev.lastIndex) }
            last.addAll(0, moved)
        }
        return chunks
    }

    private fun <T> buildNamedChunks(
        baseId: String,
        baseTitle: String,
        isAnimated: Boolean,
        chunks: List<List<SplitCandidate<T>>>,
        includeTypeSuffix: Boolean
    ): List<SplitPackChunk<T>> {
        if (chunks.isEmpty()) return emptyList()
        val typeIdSuffix = when {
            !includeTypeSuffix -> ""
            isAnimated -> "_anim"
            else -> "_static"
        }
        val typeTitleLabel = when {
            !includeTypeSuffix -> ""
            isAnimated -> "Animated"
            else -> "Static"
        }

        return chunks.mapIndexed { index, chunkItems ->
            val partSuffix = if (chunks.size == 1) "" else "_p${index + 1}"
            val fullSuffix = "$typeIdSuffix$partSuffix"
            val maxBaseLen = (MAX_IDENTIFIER_LENGTH - fullSuffix.length).coerceAtLeast(1)
            val id = baseId.take(maxBaseLen) + fullSuffix

            val title = when {
                chunks.size == 1 && !includeTypeSuffix -> baseTitle
                chunks.size == 1 && includeTypeSuffix -> "$baseTitle ($typeTitleLabel)"
                !includeTypeSuffix -> "$baseTitle (${index + 1}/${chunks.size})"
                else -> "$baseTitle ($typeTitleLabel ${index + 1}/${chunks.size})"
            }

            SplitPackChunk(
                identifier = id,
                name = title,
                animatedStickerPack = isAnimated,
                items = chunkItems
            )
        }
    }

    fun sanitizeIdentifier(raw: String): String {
        val replaced = raw.trim()
            .replace(Regex("""[^a-zA-Z0-9_.\-]"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_')
        return (replaced.ifEmpty { "tg_pack" }).take(MAX_IDENTIFIER_LENGTH)
    }
}
