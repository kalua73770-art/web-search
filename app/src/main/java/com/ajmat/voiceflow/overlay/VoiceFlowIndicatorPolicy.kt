package com.ajmat.voiceflow.overlay

/** Colors for the floating microphone: blue=connected, yellow=disconnected, green=working, red=error. */
object VoiceFlowIndicatorPolicy {
    fun colorFor(state: String, connected: Boolean): Int = when (state) {
        "CONNECT" -> 0xFFB7791F.toInt()
        "HEARING", "FINAL" -> 0xFF25845A.toInt()
        "ERROR" -> 0xFFB83232.toInt()
        "DONE", "READY" -> if (connected) 0xFF263FBD.toInt() else 0xFFB7791F.toInt()
        else -> if (connected) 0xFF263FBD.toInt() else 0xFFB7791F.toInt()
    }
}
