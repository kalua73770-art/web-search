package com.ajmat.voiceflow.speech

/** Recovery policy for Live sockets that close before the ten-minute idle window ends. */
object GeminiConnectionRecoveryPolicy {
    private val retryDelaysMs = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

    fun shouldReconnect(keepWarm: Boolean, idleForMs: Long): Boolean =
        keepWarm && !GeminiConnectionIdlePolicy.shouldClose(idleForMs.coerceAtLeast(0L))

    fun retryDelayMs(attempt: Int): Long =
        retryDelaysMs[attempt.coerceIn(0, retryDelaysMs.lastIndex)]
}
