package com.ajmat.voiceflow.overlay

/**
 * A sticky Android service may be recreated with a null Intent.
 * The persisted user choice is authoritative: disabled means no overlay.
 */
object VoiceFlowServiceStartPolicy {
    fun shouldStart(action: String?, stopAction: String, overlayEnabled: Boolean): Boolean =
        overlayEnabled && action != stopAction
}
