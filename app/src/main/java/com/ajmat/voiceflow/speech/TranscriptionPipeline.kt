package com.ajmat.voiceflow.speech

import android.content.Context
import com.ajmat.voiceflow.logging.VoiceFlowLog
import java.io.File

data class TranscriptionResult(val text: String, val usedOffline: Boolean, val elapsedMs: Long)

/** All transcription now uses Gemini Live. No offline fallback is attempted. */
object TranscriptionPipeline {
    fun transcribe(
        context: Context,
        audioFile: File,
        language: String,
        onStatus: (String) -> Unit = {},
        onProgress: (Int) -> Unit = {}
    ): TranscriptionResult {
        val startedAt = System.currentTimeMillis()
        VoiceFlowLog.info(context, "Gemini Live file transcription started; audioBytes=" +
            audioFile.length() + ", language=" + language + ".")
        try {
            onStatus("Connecting to Gemini Live…")
            val text = GeminiWavTranscriber.transcribe(audioFile, language) {
                onStatus("Gemini is transcribing…")
            }
            if (text.isBlank()) throw IllegalStateException("Gemini returned an empty transcript.")
            onProgress(100)
            val elapsed = System.currentTimeMillis() - startedAt
            VoiceFlowLog.info(context, "Gemini Live transcription succeeded in " + elapsed + " ms.")
            return TranscriptionResult(text.trim(), false, elapsed)
        } catch (error: Exception) {
            VoiceFlowLog.error(context, "Gemini Live transcription failed.", error)
            throw error
        } finally {
            if (audioFile.exists() && !audioFile.delete()) {
                VoiceFlowLog.warn(context, "Could not delete temporary audio file: " + audioFile.name)
            }
        }
    }
}
