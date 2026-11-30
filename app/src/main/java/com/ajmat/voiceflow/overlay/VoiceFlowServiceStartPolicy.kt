package com.ajmat.voiceflow.overlay

/**
 * A sticky Android service may be recreated with a null Intent.
 * The persisted user choice is authoritative: disabled means no overlay.
 */
object VoiceFlowServiceStartPolicy {
    fun shouldStart(action: String?, stopAction: String, overlayEnabled: Boolean): Boolean =
        overlayEnabled && action != stopAction

    fun shouldKeepRunningAfterTaskRemoved(overlayEnabled: Boolean): Boolean = overlayEnabled

    fun shouldClearOverlayEnabledAfterExit(
        exitReason: Int,
        userRequestedStopReason: Int,
        exitTimestampMs: Long,
        handledExitTimestampMs: Long
    ): Boolean =
        exitReason == userRequestedStopReason &&
            exitTimestampMs > 0L &&
            exitTimestampMs != handledExitTimestampMs
}
