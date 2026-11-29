package com.ajmat.voiceflow.overlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardFallbackPolicyTest {
    @Test
    fun doesNotUseClipboardWhenDirectInsertionSucceeded() {
        assertFalse(ClipboardFallbackPolicy.shouldUseClipboard(directInsertionSucceeded = true))
    }

    @Test
    fun usesClipboardOnlyWhenDirectInsertionFailed() {
        assertTrue(ClipboardFallbackPolicy.shouldUseClipboard(directInsertionSucceeded = false))
    }
}
