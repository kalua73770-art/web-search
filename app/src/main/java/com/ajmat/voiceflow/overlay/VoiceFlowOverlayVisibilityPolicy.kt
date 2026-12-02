package com.ajmat.voiceflow.overlay

/**
 * VoiceFlow itself can stay enabled in the foreground service while the floating
 * microphone is shown only when the software keyboard is currently visible.
 */
object VoiceFlowOverlayVisibilityPolicy {
    fun shouldShow(voiceFlowEnabled: Boolean, keyboardVisible: Boolean): Boolean =
        voiceFlowEnabled && keyboardVisible
}
