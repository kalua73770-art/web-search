package com.ajmat.voiceflow.speech

object GeminiLanguagePolicy {
    fun codesFor(language: String?): List<String> =
        when (language?.trim()?.lowercase()) {
            "hi", "hindi", "hi-in", "hinglish" -> listOf("hi-IN")
            "en", "english", "en-us" -> listOf("en-US")
            else -> emptyList()
        }
}