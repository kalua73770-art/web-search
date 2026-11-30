package com.ajmat.voiceflow.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiConnectionIdlePolicyTest {
    @Test
    fun keepsConnectionAliveBeforeTenMinutesOfInactivity() {
        assertFalse(GeminiConnectionIdlePolicy.shouldClose(IDLE_TIMEOUT_MS - 1L))
    }

    @Test
    fun closesConnectionAtTenMinutesOfInactivity() {
        assertTrue(GeminiConnectionIdlePolicy.shouldClose(IDLE_TIMEOUT_MS))
        assertTrue(GeminiConnectionIdlePolicy.shouldClose(IDLE_TIMEOUT_MS + 1L))
    }

    companion object {
        private const val IDLE_TIMEOUT_MS = 10 * 60 * 1_000L
    }
}
