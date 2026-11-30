package com.ajmat.voiceflow.speech

internal object GeminiLiveAuth {
    fun authorizationHeader(token: String): String {
        require(token.startsWith("auth_tokens/")) { "Invalid Gemini ephemeral token." }
        return "Token $token"
    }
}

internal object GeminiLiveConnectionErrors {
    fun closedBeforeSetup(code: Int, reason: String): String =
        "Gemini Live closed before session setup completed (code $code)." +
            if (reason.isBlank()) "" else " $reason"

    fun setupTimeout(lastStage: String): String =
        "Gemini Live timed out after 20s waiting for setupComplete; last stage: $lastStage."
}
