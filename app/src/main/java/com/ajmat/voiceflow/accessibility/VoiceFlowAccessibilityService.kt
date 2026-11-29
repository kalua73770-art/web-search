package com.ajmat.voiceflow.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ajmat.voiceflow.logging.VoiceFlowLog
import com.ajmat.voiceflow.overlay.VoiceFlowOverlayService

/**
 * Opt-in helper:
 * - detects the software keyboard and currently focused editable field;
 * - inserts VoiceFlow's final transcript into that field;
 * - reads only that focused field momentarily to preserve text and cursor position.
 *
 * Existing field content is never logged, saved, or sent to a server.
 */
class VoiceFlowAccessibilityService : AccessibilityService() {
    private val keyboardHandler = Handler(Looper.getMainLooper())
    private val immediateKeyboardRefresh = Runnable { updateKeyboardState() }
    private val delayedKeyboardRefresh = Runnable { updateKeyboardState() }

    companion object {
        @Volatile var instance: VoiceFlowAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        VoiceFlowLog.info(this, "Keyboard-aware text insertion helper connected.")
        scheduleKeyboardStateRefresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event text and window titles are intentionally ignored. Some editors (for
        // example chat composers and note canvases) do not expose a standard editable
        // node, so keyboard visibility must not depend on finding one.
        scheduleKeyboardStateRefresh()
    }

    fun refreshKeyboardState() = scheduleKeyboardStateRefresh()

    private fun scheduleKeyboardStateRefresh() {
        keyboardHandler.removeCallbacks(immediateKeyboardRefresh)
        keyboardHandler.removeCallbacks(delayedKeyboardRefresh)
        keyboardHandler.post(immediateKeyboardRefresh)
        // IME windows can appear a moment after the application focus event. Retry
        // after the transition so Samsung Keyboard is detected across app editors.
        keyboardHandler.postDelayed(delayedKeyboardRefresh, 250L)
    }

    private fun updateKeyboardState() {
        try {
            val visibleKeyboard = windows.any {
                it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
            VoiceFlowOverlayService.onKeyboardVisibilityChanged(visibleKeyboard)
        } catch (error: Exception) {
            VoiceFlowLog.warn(
                this,
                "Could not determine keyboard visibility: " + (error.message ?: "unknown error")
            )
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = window.root ?: continue

            val inputFocused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (inputFocused != null && inputFocused.isEditable && !inputFocused.isPassword) {
                root.recycle()
                return inputFocused
            }
            inputFocused?.recycle()

            // Some custom/Compose editors do not appear in findFocus(FOCUS_INPUT).
            // Walk the visible accessibility tree and use a unique editable node
            // only when it is unambiguous; never guess between multiple fields.
            val nodes = ArrayList<AccessibilityNodeInfo>()
            collectVisibleEditableNodes(root, nodes)
            root.recycle()

            val selectedIndex = EditableFieldSelectionPolicy.chooseIndex(
                nodes.map { node ->
                    EditableFieldCandidate(
                        editable = node.isEditable,
                        password = node.isPassword,
                        visible = node.isVisibleToUser,
                        inputFocused = node.isFocused,
                        accessibilityFocused = node.isAccessibilityFocused
                    )
                }
            )
            if (selectedIndex != null) {
                val selected = nodes[selectedIndex]
                nodes.forEachIndexed { index, node ->
                    if (index != selectedIndex) node.recycle()
                }
                return selected
            }
            nodes.forEach { it.recycle() }
        }
        return null
    }

    private fun collectVisibleEditableNodes(
        node: AccessibilityNodeInfo,
        output: MutableList<AccessibilityNodeInfo>
    ) {
        if (node.isEditable && !node.isPassword && node.isVisibleToUser) {
            output.add(AccessibilityNodeInfo.obtain(node))
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectVisibleEditableNodes(child, output)
            } finally {
                child.recycle()
            }
        }
    }

    /**
     * Inserts at the current selection using ACTION_SET_TEXT, without the clipboard.
     * Only the focused editable field is read, immediately in memory, to preserve
     * content before/after the cursor. Unsupported fields return false so the
     * overlay can fall back to the normal clipboard paste route.
     */
    fun insertTextIntoFocusedField(insertedText: String): Boolean {
        if (insertedText.isEmpty()) return false
        val target = findFocusedEditableNode() ?: return false
        try {
            val existing = EditableTextPolicy.contentForInsertion(
                text = target.text,
                hintText = target.hintText,
                isShowingHint = target.isShowingHintText
            )
            val selectionStart = target.textSelectionStart
            val selectionEnd = target.textSelectionEnd
            val start = if (selectionStart in 0..existing.length) selectionStart else existing.length
            val end = if (selectionEnd in start..existing.length) selectionEnd else start
            val updatedText = existing.substring(0, start) + insertedText + existing.substring(end)

            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    updatedText
                )
            }
            val changed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            target.recycle()
            if (!changed) return false

            val updatedNode = findFocusedEditableNode()
            if (updatedNode != null) {
                try {
                    val cursor = start + insertedText.length
                    val selection = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
                    }
                    updatedNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
                } finally {
                    updatedNode.recycle()
                }
            }
            VoiceFlowLog.info(this, "Transcript inserted directly into the focused text field.")
            return true
        } catch (error: Exception) {
            VoiceFlowLog.warn(
                this,
                "Direct text insertion was unavailable: " + (error.message ?: "unsupported field")
            )
            try { target.recycle() } catch (_: Exception) { }
            return false
        }
    }

    /** Clipboard fallback only for editors that reject ACTION_SET_TEXT. */
    fun pasteIntoFocusedField(): Boolean {
        val target = findFocusedEditableNode() ?: return false
        return try {
            val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            VoiceFlowLog.info(this, "Clipboard fallback paste result=" + pasted + ".")
            pasted
        } finally {
            target.recycle()
        }
    }

    override fun onInterrupt() {
        VoiceFlowLog.warn(this, "Keyboard helper was interrupted by Android.")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        keyboardHandler.removeCallbacks(immediateKeyboardRefresh)
        keyboardHandler.removeCallbacks(delayedKeyboardRefresh)
        if (instance === this) instance = null
        super.onDestroy()
    }
}
