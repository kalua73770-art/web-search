package com.ajmat.voiceflow.audio

import kotlin.math.sqrt

/** Conservative, content-free signal test used only to skip truly empty recordings. */
object AudioPresencePolicy {
    const val MIN_RMS = 250
    const val MIN_PEAK = 600
    const val MIN_VOICED_CHUNKS = 2

    data class Metrics(val rms: Int, val peak: Int)

    fun measure(samples: ShortArray, count: Int): Metrics {
        val length = count.coerceIn(0, samples.size)
        if (length == 0) return Metrics(0, 0)
        var sumSquares = 0.0
        var peak = 0
        for (index in 0 until length) {
            val value = samples[index].toInt()
            val absolute = kotlin.math.abs(value)
            if (absolute > peak) peak = absolute
            sumSquares += value.toDouble() * value.toDouble()
        }
        return Metrics(sqrt(sumSquares / length).toInt(), peak)
    }

    fun isSpeechLike(rms: Int, peak: Int): Boolean =
        rms >= MIN_RMS && peak >= MIN_PEAK

    fun hasSpeechLikeAudio(voicedChunks: Int): Boolean =
        voicedChunks >= MIN_VOICED_CHUNKS
}
