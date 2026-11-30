package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiLanguagePolicyTest {
    @Test
    fun autoLanguageLeavesModelFreeToDetect() {
        assertEquals(emptyList<String>(), GeminiLanguagePolicy.codesFor("auto"))
        assertEquals(emptyList<String>(), GeminiLanguagePolicy.codesFor(null))
    }

    @Test
    fun hindiLanguageUsesHindiIndiaLocale() {
        assertEquals(listOf("hi-IN"), GeminiLanguagePolicy.codesFor("hi"))
        assertEquals(listOf("hi-IN"), GeminiLanguagePolicy.codesFor(" Hindi "))
    }

    @Test
    fun englishLanguageUsesEnglishUsLocale() {
        assertEquals(listOf("en-US"), GeminiLanguagePolicy.codesFor("en"))
        assertEquals(listOf("en-US"), GeminiLanguagePolicy.codesFor("ENGLISH"))
    }

    @Test
    fun hinglishUsesAutoDetectionForHindiEnglishCodeSwitching() {
        assertEquals(emptyList<String>(), GeminiLanguagePolicy.codesFor("hinglish"))
    }
}