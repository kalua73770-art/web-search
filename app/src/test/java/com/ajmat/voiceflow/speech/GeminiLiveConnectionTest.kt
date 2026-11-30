package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GeminiLiveConnectionTest {
    @Test
    fun ephemeralTokenUsesAuthorizationTokenScheme() {
        assertEquals("Token auth_tokens/example", GeminiLiveAuth.authorizationHeader("auth_tokens/example"))
    }

    @Test
    fun rejectsNonEphemeralTokenForConstrainedEndpoint() {
        assertThrows(IllegalArgumentException::class.java) {
            GeminiLiveAuth.authorizationHeader("not-a-token")
        }
    }

    @Test
    fun setupTimeoutReportsTheLastHandshakeStage() {
        assertEquals(
            "Gemini Live timed out after 20s waiting for setupComplete; last stage: waiting_for_setup_complete.",
            GeminiLiveConnectionErrors.setupTimeout("waiting_for_setup_complete")
        )
    }

    @Test
    fun closeBeforeSetupProducesImmediateActionableFailure() {
        assertEquals(
            "Gemini Live closed before session setup completed (code 1000). server closed",
            GeminiLiveConnectionErrors.closedBeforeSetup(1000, "server closed")
        )
    }
}
