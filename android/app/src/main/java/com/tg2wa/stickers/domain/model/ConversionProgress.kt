package com.tg2wa.stickers.domain.model

enum class ConversionStage {
    IDLE,
    FETCHING_METADATA,
    DOWNLOADING,
    CONVERTING,
    VALIDATING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class ConversionProgress(
    val workId: String? = null,
    val packName: String = "",
    val packTitle: String = "",
    val stage: ConversionStage = ConversionStage.IDLE,
    val current: Int = 0,
    val total: Int = 0,
    val message: String = "",
    val createdPackIdentifiers: List<String> = emptyList(),
    val warningMessage: String? = null,
    val errorMessage: String? = null,
    val openDetailImmediately: Boolean = false
) {
    val fraction: Float
        get() = if (total > 0) (current.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f

    val isRunning: Boolean
        get() = stage in setOf(
            ConversionStage.FETCHING_METADATA,
            ConversionStage.DOWNLOADING,
            ConversionStage.CONVERTING,
            ConversionStage.VALIDATING
        )
}
