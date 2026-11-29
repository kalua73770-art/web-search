package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiTranscriptFormatterTest {
    @Test
    fun hindiModePreservesDevanagariTranscript() {
        val input = "मेरा नाम अजमत है"
        assertEquals(input, GeminiTranscriptFormatter.format(input, "hi"))
    }

    @Test
    fun englishTextIsUnchangedInHinglishMode() {
        val input = "Hello Ajmat, how are you?"
        assertEquals(input, GeminiTranscriptFormatter.format(input, "hinglish"))
    }

    @Test
    fun autoModePreservesModelOutput() {
        val input = "This is a test."
        assertEquals(input, GeminiTranscriptFormatter.format(input, "auto"))
    }
}