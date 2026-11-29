package com.ajmat.voiceflow.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceFlowEndpointsTest {
    @Test
    fun cloudflareGatewayIsPrimaryAndVercelIsFallback() {
        assertEquals(
            listOf(
                "https://ajmat-voiceflow-gateway.ajmat-ledger.workers.dev/api/live-token",
                "https://ajmat-voiceflow.vercel.app/api/live-token"
            ),
            VoiceFlowEndpoints.tokenEndpoints
        )
    }

    @Test
    fun healthCheckUsesGatewayBeforeVercelFallback() {
        assertEquals(
            listOf(
                "https://ajmat-voiceflow-gateway.ajmat-ledger.workers.dev/api/health",
                "https://ajmat-voiceflow.vercel.app/api/health"
            ),
            VoiceFlowEndpoints.healthEndpoints
        )
    }
}
