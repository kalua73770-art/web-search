package com.ajmat.voiceflow.speech

object GeminiLanguagePolicy {
    fun codesFor(language: String?): List<String> =
        when (language?.trim()?.lowercase()) {
            "hi", "hindi", "hi-in" -> listOf("hi-IN")
            // Hinglish is code-switched Hindi + English. A forced Hindi-only hint
            // biases recognition toward one language; let Gemini auto-detect instead.
            "hinglish" -> emptyList()
            "en", "english", "en-us" -> listOf("en-US")
            else -> emptyList()
        }
}