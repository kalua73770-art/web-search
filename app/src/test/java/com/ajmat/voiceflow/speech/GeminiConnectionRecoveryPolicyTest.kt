package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiConnectionRecoveryPolicyTest {
    @Test
    fun reconnectsAfterUnexpectedDisconnectWhileConnectionShouldStillBeWarm() {
        assertTrue(GeminiConnectionRecoveryPolicy.shouldReconnect(true, 2 * 60_000L))
        assertTrue(GeminiConnectionRecoveryPolicy.shouldReconnect(true, 9 * 60_000L))
    }

    @Test
    fun doesNotReconnectWhenKeepWarmIsDisabledOrTenMinuteIdleWindowExpired() {
        assertFalse(GeminiConnectionRecoveryPolicy.shouldReconnect(false, 2 * 60_000L))
        assertFalse(
            GeminiConnectionRecoveryPolicy.shouldReconnect(
                true,
                GeminiConnectionIdlePolicy.IDLE_TIMEOUT_MS
            )
        )
    }

    @Test
    fun retryBackoffStartsFastAndCapsAtFifteenSeconds() {
        assertEquals(1_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(0))
        assertEquals(2_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(1))
        assertEquals(4_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(2))
        assertEquals(8_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(3))
        assertEquals(15_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(4))
        assertEquals(15_000L, GeminiConnectionRecoveryPolicy.retryDelayMs(10))
    }
}
