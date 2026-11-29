package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTranscriptCompletionPolicyTest {
    @Test
    fun doesNotFinishOnFirstFinalFragment() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "I am testing", finalFinished = false,
            turnComplete = false, quietForMs = 100, timeSinceAudioEndMs = 100
        ))
    }

    @Test
    fun doesNotAcceptTranscriptThatWasAlreadyQuietBeforeAudioEnd() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "old partial transcript", finalFinished = false,
            turnComplete = true, quietForMs = 8_000, timeSinceAudioEndMs = 100
        ))
    }

    @Test
    fun waitsForPostAudioEndQuietEvenWhenCompletionMarkerArrives() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = true,
            turnComplete = false, quietForMs = 500, timeSinceAudioEndMs = 500
        ))
        assertTrue(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = true,
            turnComplete = false, quietForMs = 1_300, timeSinceAudioEndMs = 1_300
        ))
    }

    @Test
    fun waitsForQuietAfterTurnCompleteWhenFinishedFlagIsMissing() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = false,
            turnComplete = true, quietForMs = 300, timeSinceAudioEndMs = 1_300
        ))
        assertTrue(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = false,
            turnComplete = true, quietForMs = 900, timeSinceAudioEndMs = 1_300
        ))
    }

    @Test
    fun usesLongerQuietWindowWhenGeminiOmitsCompletionMarkers() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = false,
            turnComplete = false, quietForMs = 900, timeSinceAudioEndMs = 1_300
        ))
        assertTrue(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "complete sentence", finalFinished = false,
            turnComplete = false, quietForMs = 2_600, timeSinceAudioEndMs = 2_600
        ))
    }

    @Test
    fun interimTextAloneCanNeverBeInsertedAsFinalTranscript() {
        assertFalse(GeminiTranscriptCompletionPolicy.isReady(
            finalText = "", finalFinished = false,
            turnComplete = true, quietForMs = 10_000, timeSinceAudioEndMs = 10_000
        ))
    }

    @Test
    fun mergesIncrementalAndCumulativeFragmentsWithoutDuplicatingText() {
        assertEquals("Hello world", GeminiTranscriptCompletionPolicy.merge("Hello", "Hello world"))
        assertEquals("Hello world", GeminiTranscriptCompletionPolicy.merge("Hello", "world"))
    }
}
