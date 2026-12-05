package com.tg2wa.stickers.domain.converter

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode

data class FfmpegExecutionResult(
    val isSuccess: Boolean,
    val returnCode: Int,
    val outputLog: String
)

fun interface FfmpegRunner {
    fun execute(arguments: Array<String>): FfmpegExecutionResult
}

class FFmpegKitRunner : FfmpegRunner {
    override fun execute(arguments: Array<String>): FfmpegExecutionResult {
        val session = FFmpegKit.executeWithArguments(arguments)
        val rc = session.returnCode
        val success = ReturnCode.isSuccess(rc)
        return FfmpegExecutionResult(
            isSuccess = success,
            returnCode = rc?.value ?: -1,
            outputLog = session.allLogsAsString.orEmpty()
        )
    }
}

object FfmpegWebpCodec {
    const val PREFERRED_ANIM_CODEC = "libwebp_anim"
    const val FALLBACK_CODEC = "libwebp"

    fun executeWithAnimFallback(
        runner: FfmpegRunner,
        buildArgs: (codec: String) -> Array<String>
    ): FfmpegExecutionResult {
        val primary = runner.execute(buildArgs(PREFERRED_ANIM_CODEC))
        if (primary.isSuccess || !isUnknownEncoderError(primary.outputLog, PREFERRED_ANIM_CODEC)) {
            return primary
        }
        return runner.execute(buildArgs(FALLBACK_CODEC))
    }

    internal fun isUnknownEncoderError(log: String, codec: String): Boolean {
        val lower = log.lowercase()
        val c = codec.lowercase()
        return (lower.contains("unknown encoder") && lower.contains(c)) ||
            (lower.contains("encoder") && lower.contains(c) && lower.contains("not found"))
    }
}
