package com.ajmat.voiceflow.overlay

/** Clipboard is a fallback only; successful direct insertion must not touch it. */
object ClipboardFallbackPolicy {
    fun shouldUseClipboard(directInsertionSucceeded: Boolean): Boolean = !directInsertionSucceeded
}
