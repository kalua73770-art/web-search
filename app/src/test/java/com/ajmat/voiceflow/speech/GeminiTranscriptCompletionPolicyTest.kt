package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTranscriptCompletionPolicyTest {
    @Test
    fun doesNotFinishOnFirstFinalFragment() {
        assertFalse(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "I am testing",
                finalFinished = false,
                turnComplete = false,
                quietForMs = 100
            )
        )
    }

    @Test
    fun waitsForQuietAfterExplicitFinalMarker() {
        assertFalse(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = true,
                turnComplete = false,
                quietForMs = 100
            )
        )
        assertTrue(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = true,
                turnComplete = false,
                quietForMs = 500
            )
        )
    }

    @Test
    fun waitsForQuietAfterTurnCompleteWhenFinishedFlagIsMissing() {
        assertFalse(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = false,
                turnComplete = true,
                quietForMs = 300
            )
        )
        assertTrue(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = false,
                turnComplete = true,
                quietForMs = 900
            )
        )
    }

    @Test
    fun usesLongerQuietWindowWhenGeminiOmitsCompletionMarkers() {
        assertFalse(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = false,
                turnComplete = false,
                quietForMs = 900
            )
        )
        assertTrue(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "complete sentence",
                finalFinished = false,
                turnComplete = false,
                quietForMs = 2_100
            )
        )
    }

    @Test
    fun interimTextAloneCanNeverBeInsertedAsFinalTranscript() {
        assertFalse(
            GeminiTranscriptCompletionPolicy.isReady(
                finalText = "",
                finalFinished = false,
                turnComplete = true,
                quietForMs = 10_000
            )
        )
    }

    @Test
    fun mergesIncrementalAndCumulativeFragmentsWithoutDuplicatingText() {
        assertEquals("Hello world", GeminiTranscriptCompletionPolicy.merge("Hello", "Hello world"))
        assertEquals("Hello world", GeminiTranscriptCompletionPolicy.merge("Hello", "world"))
    }
}
