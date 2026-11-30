package com.ajmat.voiceflow.speech

/** Idle expiry is reset after every completed or attempted user dictation. */
object GeminiConnectionIdlePolicy {
    const val IDLE_TIMEOUT_MS = 10 * 60 * 1_000L

    fun shouldClose(idleForMs: Long): Boolean = idleForMs >= IDLE_TIMEOUT_MS
}
