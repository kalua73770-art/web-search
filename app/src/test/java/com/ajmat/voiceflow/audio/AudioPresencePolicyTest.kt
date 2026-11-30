package com.ajmat.voiceflow.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPresencePolicyTest {
    @Test
    fun silenceDoesNotCountAsSpeech() {
        val samples = ShortArray(1_600)
        val metrics = AudioPresencePolicy.measure(samples, samples.size)
        assertEquals(0, metrics.rms)
        assertEquals(0, metrics.peak)
        assertFalse(AudioPresencePolicy.isSpeechLike(metrics.rms, metrics.peak))
    }

    @Test
    fun ordinaryVoiceLevelCountsAsSpeechLikeAudio() {
        val samples = ShortArray(1_600) { if (it % 2 == 0) 1_200 else -1_200 }
        val metrics = AudioPresencePolicy.measure(samples, samples.size)
        assertTrue(AudioPresencePolicy.isSpeechLike(metrics.rms, metrics.peak))
    }

    @Test
    fun invalidSampleCountIsSafe() {
        val samples = shortArrayOf(100, -100)
        val metrics = AudioPresencePolicy.measure(samples, 0)
        assertEquals(0, metrics.rms)
        assertEquals(0, metrics.peak)
    }

    @Test
    fun requiresTwoVoiceLikeChunksToAvoidTreatingClicksAsSpeech() {
        assertFalse(AudioPresencePolicy.hasSpeechLikeAudio(1))
        assertTrue(AudioPresencePolicy.hasSpeechLikeAudio(2))
    }
}
