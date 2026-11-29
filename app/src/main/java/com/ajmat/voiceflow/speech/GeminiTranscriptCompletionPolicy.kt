package com.ajmat.voiceflow.speech

/**
 * Determines when a streamed input transcript is safe to insert.
 *
 * Gemini may deliver transcription fragments independently of turn-complete
 * messages, so we require a short quiet window after the strongest completion
 * signal available. If a model omits both markers, the longer quiet window is
 * used as a conservative fallback.
 */
object GeminiTranscriptCompletionPolicy {
    const val EXPLICIT_FINISHED_QUIET_MS = 450L
    const val TURN_COMPLETE_QUIET_MS = 750L
    const val FALLBACK_QUIET_MS = 1_500L

    fun requiredQuietMs(finalFinished: Boolean, turnComplete: Boolean): Long =
        when {
            finalFinished -> EXPLICIT_FINISHED_QUIET_MS
            turnComplete -> TURN_COMPLETE_QUIET_MS
            else -> FALLBACK_QUIET_MS
        }

    fun isReady(
        finalText: String,
        finalFinished: Boolean,
        turnComplete: Boolean,
        quietForMs: Long
    ): Boolean {
        if (finalText.isBlank()) return false
        return quietForMs >= requiredQuietMs(finalFinished, turnComplete)
    }

    /** Merges either cumulative hypotheses or incremental transcription fragments. */
    fun merge(existing: String, next: String): String {
        val left = existing.trim()
        val right = next.trim()
        if (left.isBlank()) return right
        if (right.isBlank()) return left
        if (right.startsWith(left)) return right
        if (left.startsWith(right)) return left

        val maxOverlap = minOf(left.length, right.length)
        for (overlap in maxOverlap downTo 1) {
            if (left.regionMatches(left.length - overlap, right, 0, overlap, ignoreCase = false)) {
                val remainder = right.substring(overlap).trimStart()
                return if (remainder.isBlank()) left else "$left $remainder"
            }
        }
        return "$left $right"
    }
}
