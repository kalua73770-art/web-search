package com.ajmat.voiceflow.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceFlowServiceStartPolicyTest {
    @Test
    fun stickyRestartDoesNotShowOverlayWhenVoiceFlowWasTurnedOff() {
        assertFalse(
            VoiceFlowServiceStartPolicy.shouldStart(
                action = null,
                stopAction = "com.ajmat.voiceflow.action.STOP_OVERLAY",
                overlayEnabled = false
            )
        )
    }

    @Test
    fun stopActionNeverStartsOrReattachesOverlay() {
        assertFalse(
            VoiceFlowServiceStartPolicy.shouldStart(
                action = "com.ajmat.voiceflow.action.STOP_OVERLAY",
                stopAction = "com.ajmat.voiceflow.action.STOP_OVERLAY",
                overlayEnabled = true
            )
        )
    }

    @Test
    fun explicitStartAndReconnectAreAllowedOnlyWhenEnabled() {
        assertTrue(VoiceFlowServiceStartPolicy.shouldStart(null, "STOP", true))
        assertTrue(VoiceFlowServiceStartPolicy.shouldStart("RECONNECT", "STOP", true))
        assertFalse(VoiceFlowServiceStartPolicy.shouldStart("RECONNECT", "STOP", false))
    }

    @Test
    fun clearingRecentAppsKeepsVoiceFlowEnabledUntilExplicitlyTurnedOff() {
        assertTrue(VoiceFlowServiceStartPolicy.shouldKeepRunningAfterTaskRemoved(true))
        assertFalse(VoiceFlowServiceStartPolicy.shouldKeepRunningAfterTaskRemoved(false))
    }

    @Test
    fun indicatorUsesExpectedColorsForConnectionAndWorkStates() {
        assertEquals(0xFF263FBD.toInt(), VoiceFlowIndicatorPolicy.colorFor("READY", true))
        assertEquals(0xFFB7791F.toInt(), VoiceFlowIndicatorPolicy.colorFor("READY", false))
        assertEquals(0xFFB7791F.toInt(), VoiceFlowIndicatorPolicy.colorFor("CONNECT", true))
        assertEquals(0xFF25845A.toInt(), VoiceFlowIndicatorPolicy.colorFor("HEARING", true))
        assertEquals(0xFF25845A.toInt(), VoiceFlowIndicatorPolicy.colorFor("FINAL", true))
        assertEquals(0xFFB83232.toInt(), VoiceFlowIndicatorPolicy.colorFor("ERROR", true))
    }

    @Test
    fun onlyANewUserRequestedProcessStopClearsPersistedEnabledState() {
        assertTrue(
            VoiceFlowServiceStartPolicy.shouldClearOverlayEnabledAfterExit(
                exitReason = 10,
                userRequestedStopReason = 10,
                exitTimestampMs = 5_000L,
                handledExitTimestampMs = 4_000L
            )
        )
        assertFalse(
            VoiceFlowServiceStartPolicy.shouldClearOverlayEnabledAfterExit(
                exitReason = 6,
                userRequestedStopReason = 10,
                exitTimestampMs = 5_000L,
                handledExitTimestampMs = 4_000L
            )
        )
        assertFalse(
            VoiceFlowServiceStartPolicy.shouldClearOverlayEnabledAfterExit(
                exitReason = 10,
                userRequestedStopReason = 10,
                exitTimestampMs = 4_000L,
                handledExitTimestampMs = 4_000L
            )
        )
    }

    @Test
    fun clearingRecentAppsKeepsVoiceFlowEnabledUntilExplicitlyTurnedOff() {
        assertTrue(VoiceFlowServiceStartPolicy.shouldKeepRunningAfterTaskRemoved(true))
        assertFalse(VoiceFlowServiceStartPolicy.shouldKeepRunningAfterTaskRemoved(false))
    }

    @Test
    fun indicatorUsesBlueForConnectedYellowForDisconnectedGreenForWorkAndRedForErrors() {
        assertEquals(0xFF263FBD.toInt(), VoiceFlowIndicatorPolicy.colorFor("READY", true))
        assertEquals(0xFFB7791F.toInt(), VoiceFlowIndicatorPolicy.colorFor("READY", false))
        assertEquals(0xFFB7791F.toInt(), VoiceFlowIndicatorPolicy.colorFor("CONNECT", true))
        assertEquals(0xFF25845A.toInt(), VoiceFlowIndicatorPolicy.colorFor("HEARING", true))
        assertEquals(0xFF25845A.toInt(), VoiceFlowIndicatorPolicy.colorFor("FINAL", true))
        assertEquals(0xFFB83232.toInt(), VoiceFlowIndicatorPolicy.colorFor("ERROR", true))
    }

}
