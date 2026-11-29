package com.ajmat.voiceflow.speech

import android.os.Build
import android.icu.text.Transliterator

/**
 * Formats only the final transcript. Hinglish mode transliterates Devanagari
 * into readable Latin characters using the device ICU transliterator.
 */
object GeminiTranscriptFormatter {
    fun format(text: String, outputMode: String): String {
        if (!outputMode.equals("hinglish", ignoreCase = true)) return text
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return text
        if (text.none { it in '\u0900'..'\u097F' }) return text

        return try {
            Transliterator.getInstance("Devanagari-Latin; Latin-ASCII")
                .transliterate(text)
                .replace(Regex("[ \t]+"), " ")
                .trim()
        } catch (_: Exception) {
            text
        }
    }
}