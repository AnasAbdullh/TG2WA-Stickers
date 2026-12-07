package com.tg2wa.stickers.domain.converter

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class FfmpegExecutionResult(
    val isSuccess: Boolean,
    val returnCode: Int,
    val outputLog: String
)

fun interface FfmpegRunner {
    fun execute(arguments: Array<String>): FfmpegExecutionResult
}

/**
 * Serializes heavy FFmpeg conversion passes across concurrent pack workers (`permits = 1`)
 * and tracks only the active owner's FFmpeg session IDs so cancelling one worker never
 * aborts another worker's conversion.
 */
object ConversionSemaphore {
    private val semaphore = Semaphore(permits = 1)
    private val activeOwner = AtomicReference<String?>(null)
    private val activeSessionIds = ConcurrentHashMap.newKeySet<Long>()

    suspend fun <T> withPermit(ownerId: String, block: suspend () -> T): T {
        return semaphore.withPermit {
            activeOwner.set(ownerId)
            activeSessionIds.clear()
            try {
                block()
            } finally {
                activeOwner.compareAndSet(ownerId, null)
                activeSessionIds.clear()
            }
        }
    }

    fun onSessionStarted(sessionId: Long) {
        if (activeOwner.get() != null) {
            activeSessionIds.add(sessionId)
        }
    }

    fun onSessionFinished(sessionId: Long) {
        activeSessionIds.remove(sessionId)
    }

    fun cancelOwner(ownerId: String, cancelById: (Long) -> Unit = { FFmpegKit.cancel(it) }) {
        if (activeOwner.get() == ownerId) {
            for (sessionId in activeSessionIds.toList()) {
                runCatching { cancelById(sessionId) }
            }
        }
    }
}

class FFmpegKitRunner(
    private val onSessionStarted: (Long) -> Unit = {},
    private val onSessionFinished: (Long) -> Unit = {}
) : FfmpegRunner {
    override fun execute(arguments: Array<String>): FfmpegExecutionResult {
        val latch = CountDownLatch(1)
        val session = FFmpegKit.executeWithArgumentsAsync(arguments) {
            latch.countDown()
        }
        val sessionId = session.sessionId
        onSessionStarted(sessionId)
        try {
            if (Thread.currentThread().isInterrupted) {
                FFmpegKit.cancel(sessionId)
                throw InterruptedException("FFmpeg execution interrupted")
            }
            latch.await()
        } catch (_: InterruptedException) {
            FFmpegKit.cancel(sessionId)
            Thread.currentThread().interrupt()
            return FfmpegExecutionResult(
                isSuccess = false,
                returnCode = -1,
                outputLog = session.allLogsAsString.orEmpty()
            )
        } finally {
            onSessionFinished(sessionId)
        }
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
