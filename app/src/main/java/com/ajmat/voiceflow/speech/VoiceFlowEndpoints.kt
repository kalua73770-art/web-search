package com.ajmat.voiceflow.speech

/**
 * Network entry points for the one-use Gemini token broker.
 *
 * Cloudflare is the primary edge gateway because some mobile networks have
 * trouble reaching Vercel's anycast addresses directly. Vercel remains the
 * token issuer and the only place that stores the long-lived Gemini API key.
 */
object VoiceFlowEndpoints {
    const val GATEWAY_BASE_URL =
        "https://ajmat-voiceflow-gateway.ajmat-ledger.workers.dev"
    const val VERCEL_BASE_URL = "https://ajmat-voiceflow.vercel.app"

    val tokenEndpoints: List<String> = listOf(
        "$GATEWAY_BASE_URL/api/live-token",
        "$VERCEL_BASE_URL/api/live-token"
    )

    val healthEndpoints: List<String> = listOf(
        "$GATEWAY_BASE_URL/api/health",
        "$VERCEL_BASE_URL/api/health"
    )
}
